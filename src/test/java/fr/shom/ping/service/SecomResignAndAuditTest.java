package fr.shom.ping.service;

import fr.shom.ping.exception.ServiceException;
import fr.shom.ping.exception.SecomKeystoreUnavailableException;
import fr.shom.ping.exception.SecomResignConflictException;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.dto.PublicCertificateSummaryDto;
import fr.shom.ping.model.dto.S100SignatureAuditEntryDto;
import fr.shom.ping.model.dto.SecomCertificatesStatusDto;
import fr.shom.ping.model.dto.SecomResignResultDto;
import fr.shom.ping.model.enums.CertificateValidityStatus;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.S100SignatureAuditLogRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.utils.AuditErrorSanitizer;
import fr.shom.ping.utils.S100Util;
import fr.shom.ping.utils.S124v2Util;
import jakarta.xml.bind.DatatypeConverter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.grad.secom.core.models.DataResponseObject;
import org.grad.secom.core.models.DigitalSignatureValue;
import org.grad.secom.core.models.enums.DigitalSignatureAlgorithmEnum;
import org.grad.secom.core.utils.SecomPemUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

// PISAC (spec-005 V11-09): suite integral de gobernanza criptografica OHI, rotacion de keystore, atomicidad y bitacora
class SecomResignAndAuditTest {

    private static final String TEST_KS_PASSWORD = "test-secom-ohi-password";
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 3857);

    @TempDir
    Path tempDir;

    private Path keystoreAPath;
    private Path keystoreBPath;
    private Path s124Folder;
    private PingProperties pingProperties;
    private SerieRepository serieRepository;
    private WarningService warningService;
    private WarningRepository warningRepository;
    private SecomWarningSpatialRepository secomWarningSpatialRepository;
    private S100SignatureAuditLogRepository auditLogRepository;
    private S100SignatureAuditService auditService;
    private S124WarningHydratorService hydratorService;
    private S124v2Util s124v2UtilSpy;
    private S100Util s100Util;
    private SecomService secomService;

    private final List<S100SignatureAuditLog> persistedAuditEntries = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        persistedAuditEntries.clear();
        keystoreAPath = tempDir.resolve("ks_a").resolve("keystore_a.jks");
        keystoreBPath = tempDir.resolve("ks_b").resolve("keystore_b.jks");
        s124Folder = tempDir.resolve("s124");
        Files.createDirectories(keystoreAPath.getParent());
        Files.createDirectories(keystoreBPath.getParent());
        Files.createDirectories(s124Folder);

        generateEcP384Keystore(
            keystoreAPath,
            TEST_KS_PASSWORD,
            "CN=IHO Root A, O=SHN Venezuela, C=VE",
            "CN=urn:mrn:iho:VE00:00570, O=SHN Venezuela, ST=DATA_PRODUCER, C=VE",
            "CN=SECOM Root A, O=SHN Venezuela, C=VE",
            "CN=PISAC SECOM A, O=SHN Venezuela, C=VE",
            365
        );
        generateEcP384Keystore(
            keystoreBPath,
            TEST_KS_PASSWORD,
            "CN=IHO SA Root Official, O=IHO, C=MC",
            "CN=urn:mrn:iho:VE00:00570, O=SHOMAR Venezuela, ST=DATA_PRODUCER, C=VE",
            "CN=IHO SECOM Root Official, O=IHO, C=MC",
            "CN=PISAC SECOM Rotated, O=SHOMAR Venezuela, C=VE",
            365
        );

        pingProperties = buildPropertiesWithKeystore(keystoreAPath.toString(), TEST_KS_PASSWORD);

        s124v2UtilSpy = Mockito.spy(newInstance(S124v2Util.class));
        s100Util = newInstance(S100Util.class);
        S124ExchangeSetLocator locator = new S124ExchangeSetLocator(pingProperties);

        serieRepository = Mockito.mock(SerieRepository.class);
        warningService = Mockito.mock(WarningService.class);
        warningRepository = Mockito.mock(WarningRepository.class);
        secomWarningSpatialRepository = Mockito.mock(SecomWarningSpatialRepository.class);
        auditLogRepository = Mockito.mock(S100SignatureAuditLogRepository.class);

        when(auditLogRepository.save(any(S100SignatureAuditLog.class))).thenAnswer(inv -> {
            S100SignatureAuditLog logEntry = inv.getArgument(0);
            persistedAuditEntries.add(logEntry);
            return logEntry;
        });

        auditService = new S100SignatureAuditService(auditLogRepository);
        hydratorService = new S124WarningHydratorService(warningRepository);
        secomService = new SecomService(
            pingProperties,
            s124v2UtilSpy,
            s100Util,
            serieRepository,
            warningService,
            warningRepository,
            locator,
            secomWarningSpatialRepository,
            auditService,
            hydratorService
        );
    }

    @Test
    void embeddedTestKeystoreDetectionIsStrictlyOriginBasedAndAllowsResignForValidation() throws Exception {
        // 1) Ruta absoluta en disco (aunque Subject contenga SHN o Test) => embeddedTestKeystore == false
        assertThat(secomService.isEmbeddedTestKeystore()).isFalse();
        SecomCertificatesStatusDto externalStatus = secomService.getCertificatesStatus();
        assertThat(externalStatus.keystoreAvailable()).isTrue();
        assertThat(externalStatus.embeddedTestKeystore()).isFalse();
        assertThat(externalStatus.certificates()).hasSize(4);

        // 2) KEYSTORE_PATH vacio o ruta relativa de classpath => embeddedTestKeystore == true
        pingProperties.getKeystore().setPath("");
        assertThat(secomService.isEmbeddedTestKeystore()).isTrue();

        pingProperties.getKeystore().setPath("   ");
        assertThat(secomService.isEmbeddedTestKeystore()).isTrue();

        // 3) Verifica que con un keystore embebido en classpath (embeddedTestKeystore == true) resign-published
        // se permite y firma correctamente (necesario para validar en entorno de pruebas 192.168.2.182)
        Path classpathKeystore = Path.of("target", "test-classes", "secom", "test_embedded_spec005.jks");
        Files.createDirectories(classpathKeystore.getParent());
        Files.copy(keystoreAPath, classpathKeystore, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try {
            pingProperties.getKeystore().setPath("secom/test_embedded_spec005.jks");
            assertThat(secomService.isEmbeddedTestKeystore()).isTrue();

            Warning warning = buildCoastalWarning(7, 2026);
            when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
                .thenReturn(List.of(warning.getId()));
            when(warningRepository.findById(warning.getId())).thenReturn(Optional.of(warning));

            SecomResignResultDto resignResult = secomService.resignAllPublishedWarnings("qa.182@shn.gob.ve");
            assertThat(resignResult.embeddedTestKeystore()).isTrue();
            assertThat(resignResult.packagesResignedSuccess()).isEqualTo(2);
            assertThat(resignResult.packagesFailedCount()).isZero();
        } finally {
            Files.deleteIfExists(classpathKeystore);
        }
    }

    @Test
    void publishAuditUsesRequiredPropagationAndRecordsBothLanguagesWithZeroStagingRemnants() throws Exception {
        // Verifica el contrato transaccional: PUBLISH SUCCESS usa REQUIRED (evita huerfanos si approve hace rollback),
        // mientras PUBLISH FAILURE y RESIGN usan REQUIRES_NEW.
        Method publishSuccessMethod = S100SignatureAuditService.class.getMethod(
            "recordPublishSuccess", S100SignatureAuditLog.class
        );
        Method publishFailureMethod = S100SignatureAuditService.class.getMethod(
            "recordPublishFailure", S100SignatureAuditLog.class
        );
        Method resignEntryMethod = S100SignatureAuditService.class.getMethod(
            "recordResignEntry", S100SignatureAuditLog.class
        );
        assertThat(publishSuccessMethod.getAnnotation(Transactional.class).propagation())
            .isEqualTo(Propagation.REQUIRED);
        assertThat(publishFailureMethod.getAnnotation(Transactional.class).propagation())
            .isEqualTo(Propagation.REQUIRES_NEW);
        assertThat(resignEntryMethod.getAnnotation(Transactional.class).propagation())
            .isEqualTo(Propagation.REQUIRES_NEW);

        Warning warning = buildCoastalWarning(10, 2026);
        warning.setApprovedBy(ServiceUser.builder().id(UUID.randomUUID()).email("aprobador.ohi@shn.gob.ve").build());

        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning);

        assertThat(persistedAuditEntries).hasSize(2);
        assertThat(persistedAuditEntries)
            .extracting(S100SignatureAuditLog::getLanguage)
            .containsExactly("en", "es");
        for (S100SignatureAuditLog row : persistedAuditEntries) {
            assertThat(row.getBatchId()).isNull();
            assertThat(row.getOperationType()).isEqualTo(SignatureOperationType.PUBLISH);
            assertThat(row.getStatus()).isEqualTo(SignatureAuditStatus.SUCCESS);
            assertThat(row.getTriggeredBy()).isEqualTo("aprobador.ohi@shn.gob.ve");
            assertThat(row.getGmlSha384()).matches("^[0-9a-f]{96}$");
            assertThat(row.getZipSha256()).matches("^[0-9a-f]{64}$");
            assertThat(row.getS100CertSerial()).isNotBlank();
            assertThat(row.getS100CertSha256()).matches("^[0-9A-F]{64}$");
            assertThat(row.getSecomCertSerial()).isNotBlank();
            assertThat(row.getSecomCertSha256()).matches("^[0-9A-F]{64}$");
            assertThat(row.getErrorCode()).isNull();
            assertThat(row.getErrorSummary()).isNull();
        }

        try (Stream<Path> walk = Files.walk(s124Folder)) {
            assertThat(walk.map(p -> p.getFileName().toString()))
                .noneMatch(name -> name.startsWith(".staging-") || name.endsWith(".tmp") || "S100_ROOT".equals(name));
        }
    }

    @Test
    void resignAllPublishedWarningsRotatesKeystoreAtomicallySkipsScenarioBAndVerifiesNewSignatures() throws Exception {
        Warning s124Warning = buildCoastalWarning(12, 2026);
        Warning scenarioBNotice = buildNoticeToMarinersScenarioB(99, 2026);
        Serie coastalSerie = s124Warning.getSerie();

        // 1) Publicacion inicial firmada con Keystore A
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), s124Warning, "aprobador@shn.gob.ve");
        X509Certificate s100CertA = loadCert(keystoreAPath, "shn");
        X509Certificate secomCertA = loadCert(keystoreAPath, "ping_secom");
        X509Certificate s100CertB = loadCert(keystoreBPath, "shn");
        X509Certificate secomCertB = loadCert(keystoreBPath, "ping_secom");

        persistedAuditEntries.clear();

        // 2) Se instala en caliente Keystore B (sin reiniciar ni recompilar)
        pingProperties.getKeystore().setPath(keystoreBPath.toString());

        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
            .thenReturn(List.of(s124Warning.getId(), scenarioBNotice.getId()));
        when(warningRepository.findById(s124Warning.getId())).thenReturn(Optional.of(s124Warning));
        when(warningRepository.findById(scenarioBNotice.getId())).thenReturn(Optional.of(scenarioBNotice));

        SecomResignResultDto result = secomService.resignAllPublishedWarnings("admin.funcional@shn.gob.ve");

        assertThat(result.batchId()).isNotNull();
        assertThat(result.triggeredBy()).isEqualTo("admin.funcional@shn.gob.ve");
        assertThat(result.totalPublishedEvaluated()).isEqualTo(2);
        assertThat(result.eligibleWarningsCount()).isEqualTo(1);
        assertThat(result.skippedNonS124WarningsCount()).isEqualTo(1);
        assertThat(result.packagesResignedSuccess()).isEqualTo(2);
        assertThat(result.packagesFailedCount()).isZero();
        assertThat(result.failures()).isEmpty();
        assertThat(result.s100CertificateSubject()).contains("O=SHOMAR Venezuela");
        assertThat(result.s100CertificateSerial()).isNotEqualTo(s100CertA.getSerialNumber().toString(16).toUpperCase());

        // 3) Verifica bitacora RESIGN agrupada bajo batchId
        assertThat(persistedAuditEntries).hasSize(2);
        assertThat(persistedAuditEntries).allSatisfy(entry -> {
            assertThat(entry.getBatchId()).isEqualTo(result.batchId());
            assertThat(entry.getOperationType()).isEqualTo(SignatureOperationType.RESIGN);
            assertThat(entry.getStatus()).isEqualTo(SignatureAuditStatus.SUCCESS);
            assertThat(entry.getTriggeredBy()).isEqualTo("admin.funcional@shn.gob.ve");
            assertThat(entry.getS100CertSerial()).isEqualTo(result.s100CertificateSerial());
            assertThat(entry.getSecomCertSerial()).isEqualTo(result.secomCertificateSerial());
        });

        // 4) Verifica criptograficamente que el sobre SECOM /v1/object y el paquete S-100 Parte 15 validan con Keystore B
        when(serieRepository.checkIfServiceInstanceIsAvailable("advertencia_costera_ve_en")).thenReturn(true);
        when(serieRepository.findOneByNameIgnoreCase(argThat(s -> "ADVERTENCIA COSTERA VE".equalsIgnoreCase(s))))
            .thenReturn(Optional.of(coastalSerie));
        when(secomWarningSpatialRepository.findPublishedWarnings(
            eq(coastalSerie.getId()), isNull(), isNull(), isNull(), isNull(), eq(1), eq(10)
        )).thenReturn(new SecomFilteredWarningsPage(List.of(s124Warning), 1));

        GetResponseObjectDto secomObj = secomService.getResponseObject(
            "advertencia_costera_ve_en",
            SecomGetResponseObjectSearchCriteria.builder().page(1).pageSize(10).build()
        );
        DataResponseObject dataObj = secomObj.getDataResponseObject().get(0);
        DigitalSignatureValue sigVal = dataObj.getExchangeMetadata().getDigitalSignatureValue();

        X509Certificate deliveredSecomCert = SecomPemUtils.getCertFromPem(sigVal.getPublicCertificate());
        assertThat(deliveredSecomCert.getSerialNumber()).isEqualTo(secomCertB.getSerialNumber());
        assertThat(deliveredSecomCert.getSerialNumber()).isNotEqualTo(secomCertA.getSerialNumber());

        byte[] rawZipBytes = Base64.getDecoder().decode(new String(dataObj.getData(), StandardCharsets.UTF_8));
        byte[] secomSigBytes = DatatypeConverter.parseHexBinary(sigVal.getDigitalSignature());

        Signature secomVerifierB = Signature.getInstance(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA.getValue());
        secomVerifierB.initVerify(secomCertB.getPublicKey());
        secomVerifierB.update(rawZipBytes);
        assertThat(secomVerifierB.verify(secomSigBytes)).isTrue();

        Signature secomVerifierOldA = Signature.getInstance(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA.getValue());
        secomVerifierOldA.initVerify(secomCertA.getPublicKey());
        secomVerifierOldA.update(rawZipBytes);
        assertThat(secomVerifierOldA.verify(secomSigBytes)).isFalse();

        // Verifica firma interna S-100 Parte 15 (CATALOG.SIGN y .gml) contra s100CertB
        Map<String, byte[]> zipEntries = unzipEntries(rawZipBytes);
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document catalogSignDoc = dbf.newDocumentBuilder().parse(
            new ByteArrayInputStream(zipEntries.get("S100_ROOT/CATALOG.SIGN"))
        );
        Element catSigEl = (Element) catalogSignDoc.getDocumentElement()
            .getElementsByTagNameNS("http://www.iho.int/s100/se/5.0", "digitalSignature").item(0);
        byte[] catSigDer = Base64.getDecoder().decode(catSigEl.getTextContent().trim());

        Signature s100VerifierB = Signature.getInstance("SHA384withECDSA");
        s100VerifierB.initVerify(s100CertB.getPublicKey());
        s100VerifierB.update(zipEntries.get("S100_ROOT/CATALOG.XML"));
        assertThat(s100VerifierB.verify(catSigDer)).isTrue();
    }

    @Test
    void isolatedWarningFailurePreservesPreviousZipOnDiskSanitizesErrorAndContinuesBatch() throws Exception {
        Warning warningFailing = buildCoastalWarning(21, 2026);
        Warning warningHealthy = buildCoastalWarning(22, 2026);

        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warningFailing, "aprobador@shn.gob.ve");
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warningHealthy, "aprobador@shn.gob.ve");

        Path failingZipEn = s124Folder.resolve("VE00/2026/124VE00C002126E/124VE00C002126E.ZIP");
        Path failingSignEn = s124Folder.resolve("VE00/2026/124VE00C002126E/124VE00C002126E.SIGN.hex");
        byte[] originalZipBytes = Files.readAllBytes(failingZipEn);
        byte[] originalSignBytes = Files.readAllBytes(failingSignEn);

        persistedAuditEntries.clear();
        pingProperties.getKeystore().setPath(keystoreBPath.toString());

        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
            .thenReturn(List.of(warningFailing.getId(), warningHealthy.getId()));
        when(warningRepository.findById(warningFailing.getId())).thenReturn(Optional.of(warningFailing));
        when(warningRepository.findById(warningHealthy.getId())).thenReturn(Optional.of(warningHealthy));

        // Simula error con ruta sensible y password al generar GML del aviso #21 solamente
        doAnswer(inv -> {
            throw new ServiceException(
                "Corrupt GML at /DATA/pisac/secom/secom_keystore.jks password=TOP_SECRET_VALUE"
            );
        }).when(s124v2UtilSpy).generateGmlDatasetFile(any(File.class), eq(warningFailing), any(String.class));

        SecomResignResultDto result = secomService.resignAllPublishedWarnings("admin@shn.gob.ve");

        assertThat(result.eligibleWarningsCount()).isEqualTo(2);
        assertThat(result.packagesResignedSuccess()).isEqualTo(2);
        assertThat(result.packagesFailedCount()).isEqualTo(2);
        assertThat(result.failures()).hasSize(2);
        assertThat(result.failures()).allSatisfy(failure -> {
            assertThat(failure.warningId()).isEqualTo(warningFailing.getId());
            assertThat(failure.errorCode()).isEqualTo("s124.gml.generation-failed");
            assertThat(failure.errorSummary())
                .doesNotContain("/DATA/pisac")
                .doesNotContain("secom_keystore.jks")
                .doesNotContain("TOP_SECRET_VALUE");
        });

        // El paquete previo en disco del aviso fallido permanece intacto byte a byte
        assertThat(Files.readAllBytes(failingZipEn)).isEqualTo(originalZipBytes);
        assertThat(Files.readAllBytes(failingSignEn)).isEqualTo(originalSignBytes);

        // Ningun directorio .staging-* residual queda en disco
        try (Stream<Path> walk = Files.walk(s124Folder)) {
            assertThat(walk.map(p -> p.getFileName().toString()))
                .noneMatch(name -> name.startsWith(".staging-") || name.endsWith(".tmp"));
        }

        assertThat(persistedAuditEntries).hasSize(4);
        assertThat(persistedAuditEntries.stream().filter(e -> e.getStatus() == SignatureAuditStatus.FAILED).count())
            .isEqualTo(2);
        assertThat(persistedAuditEntries.stream().filter(e -> e.getStatus() == SignatureAuditStatus.SUCCESS).count())
            .isEqualTo(2);
    }

    @Test
    void concurrentResignThrows409ConflictAndReleasesLockInFinally() throws Exception {
        Warning warning = buildCoastalWarning(30, 2026);
        CountDownLatch insideFirstResign = new CountDownLatch(1);
        CountDownLatch allowFirstToFinish = new CountDownLatch(1);

        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED)).thenAnswer(inv -> {
            insideFirstResign.countDown();
            assertThat(allowFirstToFinish.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(warning.getId());
        });
        when(warningRepository.findById(warning.getId())).thenReturn(Optional.of(warning));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<SecomResignResultDto> firstCall = pool.submit(
                () -> secomService.resignAllPublishedWarnings("admin1@shn.gob.ve")
            );
            assertThat(insideFirstResign.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> secomService.resignAllPublishedWarnings("admin2@shn.gob.ve"))
                .isInstanceOf(SecomResignConflictException.class)
                .hasMessage(SecomResignConflictException.ERROR_CODE);

            allowFirstToFinish.countDown();
            SecomResignResultDto firstResult = firstCall.get(10, TimeUnit.SECONDS);
            assertThat(firstResult.packagesResignedSuccess()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }

        // Tras finalizar el primero, el candado quedo liberado en finally y permite una nueva ejecucion
        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
            .thenReturn(List.of());
        SecomResignResultDto subsequent = secomService.resignAllPublishedWarnings("admin2@shn.gob.ve");
        assertThat(subsequent.totalPublishedEvaluated()).isZero();
    }

    @Test
    void brokenKeystoreFailsPreFlightWithoutTouchingExistingPackagesAndStatusRemainsOpaque() throws Exception {
        Warning warning = buildCoastalWarning(40, 2026);
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning, "aprobador@shn.gob.ve");
        Path zipEn = s124Folder.resolve("VE00/2026/124VE00C004026E/124VE00C004026E.ZIP");
        byte[] originalZipBytes = Files.readAllBytes(zipEn);

        Path missingKeystore = tempDir.resolve("nonexistent").resolve("secret_prod.jks");
        pingProperties.getKeystore().setPath(missingKeystore.toString());

        SecomCertificatesStatusDto statusDto = secomService.getCertificatesStatus();
        assertThat(statusDto.keystoreAvailable()).isFalse();
        assertThat(statusDto.errorCode()).isEqualTo(SecomKeystoreUnavailableException.CODE_UNAVAILABLE);
        assertThat(statusDto.toString())
            .doesNotContain("secret_prod.jks")
            .doesNotContain(TEST_KS_PASSWORD);

        assertThatThrownBy(() -> secomService.resignAllPublishedWarnings("admin@shn.gob.ve"))
            .isInstanceOf(SecomKeystoreUnavailableException.class);

        assertThat(Files.readAllBytes(zipEn)).isEqualTo(originalZipBytes);

        // Candado liberado en finally tras fallo pre-flight: al restaurar keystore valido, funciona de inmediato
        pingProperties.getKeystore().setPath(keystoreBPath.toString());
        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
            .thenReturn(List.of());
        assertThat(secomService.resignAllPublishedWarnings("admin@shn.gob.ve").packagesFailedCount()).isZero();
    }

    @Test
    void certificatesStatusDetectsExpiringSoonAndAuditServicePaginatesWithValidation() throws Exception {
        Path shortLivedKs = tempDir.resolve("ks_expiring").resolve("short_lived.jks");
        Files.createDirectories(shortLivedKs.getParent());
        generateEcP384Keystore(
            shortLivedKs,
            TEST_KS_PASSWORD,
            "CN=Root Short, O=IHO, C=MC",
            "CN=urn:mrn:iho:VE00:00570, O=SHOMAR, ST=DATA_PRODUCER, C=VE",
            "CN=SECOM Root Short, O=IHO, C=MC",
            "CN=PISAC SECOM Short, O=SHOMAR, C=VE",
            10
        );
        pingProperties.getKeystore().setPath(shortLivedKs.toString());

        SecomCertificatesStatusDto status = secomService.getCertificatesStatus();
        assertThat(status.keystoreAvailable()).isTrue();
        assertThat(status.certificates())
            .extracting(PublicCertificateSummaryDto::validityStatus)
            .containsOnly(CertificateValidityStatus.EXPIRING_SOON);

        // Validacion de paginacion y sanitizador
        assertThatThrownBy(() -> auditService.searchAuditLog(null, null, null, null, -1, 20))
            .hasMessage(S100SignatureAuditService.INVALID_FILTER_CODE);
        assertThatThrownBy(() -> auditService.searchAuditLog(null, null, null, null, 0, 101))
            .hasMessage(S100SignatureAuditService.INVALID_FILTER_CODE);

        S100SignatureAuditLog sampleLog = S100SignatureAuditLog.builder()
            .id(UUID.randomUUID())
            .signedAtUtc(Instant.parse("2026-12-15T18:00:00Z"))
            .warningId(UUID.randomUUID())
            .warningFullNumber("ADVERTENCIA COSTERA VE 5/26")
            .language("es")
            .datasetIdentifier("124VE00C000526S")
            .operationType(SignatureOperationType.PUBLISH)
            .status(SignatureAuditStatus.SUCCESS)
            .s100SigningAlgorithm("SHA384withECDSA")
            .secomSigningAlgorithm("SHA2_384_WITH_ECDSA")
            .triggeredBy("aprobador@shn.gob.ve")
            .build();
        when(auditLogRepository.findFiltered(any(), any(), any(), any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(sampleLog)));

        PageResponseDto<S100SignatureAuditEntryDto> page = auditService.searchAuditLog(null, null, null, null, 0, 20);
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.pageable().pageNumber()).isZero();
        assertThat(page.content().get(0).datasetIdentifier()).isEqualTo("124VE00C000526S");

        String sanitized = AuditErrorSanitizer.sanitizeText(
            "Error opening C:\\Users\\admin\\secom.p12 or /DATA/pisac/secom/secom_keystore.jks with storepass=MySecret123!"
        );
        assertThat(sanitized)
            .doesNotContain("C:\\Users")
            .doesNotContain("/DATA/pisac")
            .doesNotContain("secom_keystore.jks")
            .doesNotContain("secom.p12")
            .doesNotContain("MySecret123!");

        String sanitizedSql = AuditErrorSanitizer.sanitizeText(
            "JDBC error executing [SELECT w.id, w.telex FROM warning w WHERE w.id = '123']; nested failure"
        );
        assertThat(sanitizedSql)
            .contains("[SQL]")
            .doesNotContainIgnoringCase("SELECT w.id")
            .doesNotContainIgnoringCase("FROM warning");
    }

    private PingProperties buildPropertiesWithKeystore(String ksPath, String ksPassword) {
        return PingProperties.builder()
            .generatedS124Folder(s124Folder.toString())
            .s124sanitizeRegex("[/\\\\:*?\"<>|]")
            .s100RootFolderName("S100_ROOT")
            .s124FolderName("S-124")
            .datasetFilesFolderName("DATASET_FILES")
            .secomPageSizeMax(40)
            .keystore(
                PingProperties.KeyStoreConfiguration.builder()
                    .path(ksPath)
                    .type("JKS")
                    .password(ksPassword)
                    .s100(
                        PingProperties.S100CertificateConfiguration.builder()
                            .aliasCa("s100_root")
                            .aliasShom("shn")
                            .signingAlgorithm("SHA384withECDSA")
                            .build()
                    )
                    .secom(
                        PingProperties.SECOMCertificateConfiguration.builder()
                            .aliasCa("secom_root")
                            .aliasSecom("ping_secom")
                            .digitalSignatureAlgorithm("SHA2_384_WITH_ECDSA")
                            .compressionFlag(false)
                            .build()
                    )
                    .build()
            )
            .shomOrganizationInfo(
                PingProperties.ShomOrganizationInfo.builder()
                    .name("Servicio de Hidrografia, Oceanografia, Meteorologia y Cartografiado Nautico (SHOMAR Venezuela)")
                    .address("Playa Grande, La Guaira")
                    .country("Venezuela")
                    .electronicMailAddress("shnayunav@shn.gob.ve")
                    .function("information")
                    .linkage("https://pisac.shn.gob.ve")
                    .resourceName("PISAC")
                    .build()
            )
            .build();
    }

    private static Warning buildCoastalWarning(int number, int year) {
        MaritimeService service = MaritimeService.builder()
            .name("SHOMAR")
            .ihoProducerCode("VE00")
            .s124DataProducer(true)
            .build();

        Serie serie = Serie.builder()
            .id(UUID.randomUUID())
            .name("ADVERTENCIA COSTERA VE")
            .internationalName("COASTAL WARNING VE")
            .type(SerieType.COASTAL_NAVIGATIONAL_WARNING)
            .s124Identifier("C")
            .maritimeService(service)
            .mandatoryLanguages(Set.of("es", "en"))
            .optionalLanguages(Set.of())
            .build();

        Coordinate[] ring = new Coordinate[]{
            new Coordinate(-7450500, 1186000),
            new Coordinate(-7440000, 1186000),
            new Coordinate(-7440000, 1196000),
            new Coordinate(-7450500, 1186000)
        };
        Polygon polygon = GEOMETRY_FACTORY.createPolygon(ring);

        Set<Feature> geometries = new LinkedHashSet<>();
        geometries.add(Feature.builder().geometry(polygon).build());

        Set<LocalizedText> info = new LinkedHashSet<>();
        info.add(LocalizedText.builder().language("es").text("Faro apagado en La Guaira.").build());
        info.add(LocalizedText.builder().language("en").text("Lighthouse unlit at La Guaira.").build());

        FeaturePart part = FeaturePart.builder()
            .position(1)
            .geometries(geometries)
            .information(info)
            .warningHazardTypeDetails(Set.of(WarningHazardTypeDetails.LIGHT_UNLIT))
            .build();

        TreeSet<FeaturePart> parts = new TreeSet<>();
        parts.add(part);

        return Warning.builder()
            .id(UUID.randomUUID())
            .status(WarningStatus.PUBLISHED)
            .serie(serie)
            .serieS124Identifier("C")
            .maritimeServiceihoProducerCode("VE00")
            .nameOfSeries("ADVERTENCIA COSTERA VE")
            .warningNumber(number)
            .year(year)
            .publicationTime(Instant.parse("2026-12-10T12:00:00Z"))
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .featureParts(parts)
            .build();
    }

    private static Warning buildNoticeToMarinersScenarioB(int number, int year) {
        MaritimeService service = MaritimeService.builder()
            .name("SHOMAR")
            .ihoProducerCode("VE00")
            .s124DataProducer(true)
            .build();
        Serie noticeSerie = Serie.builder()
            .id(UUID.randomUUID())
            .name("AVISO A LOS NAVEGANTES VE")
            .type(SerieType.LOCAL_NOTICE_TO_MARINER)
            .s124Identifier("N")
            .maritimeService(service)
            .mandatoryLanguages(Set.of("es"))
            .build();
        return Warning.builder()
            .id(UUID.randomUUID())
            .status(WarningStatus.PUBLISHED)
            .serie(noticeSerie)
            .serieS124Identifier("N")
            .maritimeServiceihoProducerCode("VE00")
            .nameOfSeries("AVISO A LOS NAVEGANTES VE")
            .warningNumber(number)
            .year(year)
            .publicationTime(Instant.parse("2026-12-10T12:00:00Z"))
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .build();
    }

    private static X509Certificate loadCert(Path ksPath, String alias) throws Exception {
        KeyStore ks = KeyStore.getInstance("JKS");
        try (InputStream in = Files.newInputStream(ksPath)) {
            ks.load(in, TEST_KS_PASSWORD.toCharArray());
        }
        return (X509Certificate) ks.getCertificate(alias);
    }

    private static Map<String, byte[]> unzipEntries(byte[] zipBytes) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName().replace('\\', '/'), zis.readAllBytes());
            }
        }
        return entries;
    }

    private static <T> T newInstance(Class<T> clazz) throws Exception {
        Constructor<T> ctor = clazz.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void generateEcP384Keystore(
        Path ksFile,
        String password,
        String s100RootDn,
        String s100LeafDn,
        String secomRootDn,
        String secomLeafDn,
        int validityDays
    ) throws Exception {
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Path work = ksFile.getParent();
        createSignedEcPair(keytool, ksFile, work, password, "s100_root", s100RootDn, "shn", s100LeafDn, validityDays);
        createSignedEcPair(keytool, ksFile, work, password, "secom_root", secomRootDn, "ping_secom", secomLeafDn, validityDays);
    }

    private static void createSignedEcPair(
        String keytool,
        Path ksFile,
        Path work,
        String password,
        String rootAlias,
        String rootDname,
        String leafAlias,
        String leafDname,
        int validityDays
    ) throws Exception {
        String validity = Integer.toString(validityDays);
        runKeytool(List.of(
            keytool, "-genkeypair", "-alias", rootAlias, "-dname", rootDname,
            "-keyalg", "EC", "-groupname", "secp384r1", "-sigalg", "SHA384withECDSA", "-validity", validity,
            "-ext", "bc:c=ca:true,pathlen:0", "-ext", "ku:c=keyCertSign,cRLSign",
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
        runKeytool(List.of(
            keytool, "-genkeypair", "-alias", leafAlias, "-dname", leafDname,
            "-keyalg", "EC", "-groupname", "secp384r1", "-sigalg", "SHA384withECDSA", "-validity", validity,
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
        Path csr = work.resolve(leafAlias + ".csr");
        Path crt = work.resolve(leafAlias + ".crt");
        runKeytool(List.of(
            keytool, "-certreq", "-alias", leafAlias, "-sigalg", "SHA384withECDSA", "-file", csr.toString(),
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
        runKeytool(List.of(
            keytool, "-gencert", "-alias", rootAlias, "-infile", csr.toString(), "-outfile", crt.toString(),
            "-sigalg", "SHA384withECDSA", "-validity", validity,
            "-ext", "bc:c=ca:false", "-ext", "ku:c=digitalSignature,nonRepudiation,keyEncipherment",
            "-ext", "aia=ocsp:uri:http://127.0.0.1:1/ocsp",
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
        runKeytool(List.of(
            keytool, "-importcert", "-alias", leafAlias, "-file", crt.toString(),
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
    }

    private static void runKeytool(List<String> command) throws Exception {
        Process process = new ProcessBuilder(new ArrayList<>(command))
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("keytool failed (" + exitCode + "): " + output);
        }
    }
}
