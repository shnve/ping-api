package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.ForbiddenException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.exception.S124Exception;
import fr.shom.ping.exception.SecomException;
import fr.shom.ping.exception.SecomKeystoreUnavailableException;
import fr.shom.ping.exception.SecomResignConflictException;
import fr.shom.ping.exception.ServiceException;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.GetSummaryResponseObjectDto;
import fr.shom.ping.model.dto.PingResponseObjectDto;
import fr.shom.ping.model.dto.PublicCertificateSummaryDto;
import fr.shom.ping.model.dto.ResignFailureItemDto;
import fr.shom.ping.model.dto.SecomCertificatesStatusDto;
import fr.shom.ping.model.dto.SecomResignResultDto;
import fr.shom.ping.model.dto.SummaryObjectDto;
import fr.shom.ping.model.enums.CertificateValidityStatus;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.model.predicate.SecomSummarySearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.SecomWarningSpatialRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.service.S124WarningHydratorService.CandidateDisposition;
import fr.shom.ping.service.S124WarningHydratorService.HydratedWarningCandidate;
import fr.shom.ping.utils.AuditErrorSanitizer;
import fr.shom.ping.utils.DigitalSignatureUtils;
import fr.shom.ping.utils.S100Util;
import fr.shom.ping.utils.S124DownloadUtil;
import fr.shom.ping.utils.S124FeatureCatalogue;
import fr.shom.ping.utils.S124v2Util;
import fr.shom.ping.utils.SecomGeometryValidator;
import fr.shom.ping.utils.SecomTemporalFilterParser;
import fr.shom.ping.utils.ZipUtil;
import jakarta.xml.bind.DatatypeConverter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAKey;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.security.auth.x500.X500Principal;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.grad.secom.core.models.CapabilityObject;
import org.grad.secom.core.models.CapabilityResponseObject;
import org.grad.secom.core.models.DataResponseObject;
import org.grad.secom.core.models.DigitalSignatureValue;
import org.grad.secom.core.models.ImplementedInterfaces;
import org.grad.secom.core.models.PaginationObject;
import org.grad.secom.core.models.SECOM_ExchangeMetadataObject;
import org.grad.secom.core.models.SummaryObject;
import org.grad.secom.core.models.enums.AckRequestEnum;
import org.grad.secom.core.models.enums.ContainerTypeEnum;
import org.grad.secom.core.models.enums.DigitalSignatureAlgorithmEnum;
import org.grad.secom.core.models.enums.InfoStatusEnum;
import org.grad.secom.core.models.enums.SECOM_DataProductType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import static fr.shom.ping.model.enums.WarningStatus.PUBLISHED;
import static fr.shom.ping.utils.S124Util.INTERNATIONAL_LANGUAGE;
import static java.util.Collections.singletonList;
import static java.util.Optional.ofNullable;
import static org.springframework.util.StringUtils.cleanPath;

@Slf4j
@Service
public class SecomService {

    public static final String SECOM_SIGNING_ALGORITHM = "SHA384withECDSA";

    public static final String S100_SIGNING_ALGORITHM = "SHA384withECDSA";

    public static final String DEFAULT_EMBEDDED_KEYSTORE_PATH = "secom/secom_keystore.jks";

    private static final String KEY_STORE_TYPE = "JKS";

    private static final String FILE_PREFIX = "file:";

    private static final String DATASET_FILE_NAME_FORMAT = "%s.gml";

    private static final String DEFAULT_LANG_IDENTIFIER_ES = "S";

    private static final String DEFAULT_LANG_IDENTIFIER_EN = "E";
    public static final String SIGN_EXT = ".SIGN";
    public static final String SIGN_HEX_EXT = ".SIGN.hex";
    public static final String CATALOG_XML_FILENAME = "CATALOG.XML";
    public static final String CATALOG_SIGN_FILENAME = "CATALOG.SIGN";
    public static final String ZIP_EXT = ".ZIP";
    public static final String ZIP_BASE_64_EXT = ".ZIP.base64";
    public static final String PROTECTION_SCHEME = "SECOM";
    public static final DigitalSignatureAlgorithmEnum SECOM_DIGITAL_SIGNATURE_ALGORITHM = DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA;
    private static final int DEFAULT_SECOM_PAGE_SIZE_MAX = 40;
    private static final int EXPIRING_SOON_THRESHOLD_DAYS = 30;
    private static final int MAX_REPORTED_FAILURES = 50;
    private static final byte[] KEYSTORE_PREFLIGHT_PROBE_BYTES = "PISAC-S100-PROBE".getBytes(StandardCharsets.UTF_8);
    private static final Pattern UNLOCODE_PATTERN = Pattern.compile("^[A-Z]{5}$");

    private final PingProperties pingProperties;

    private final S124v2Util s124v2Util;

    private final S100Util s100Util;

    private final SerieRepository serieRepository;

    private final WarningService warningService;

    private final WarningRepository warningRepository;

    private final S124ExchangeSetLocator s124ExchangeSetLocator;

    private final SecomWarningSpatialRepository secomWarningSpatialRepository;

    private final S100SignatureAuditService s100SignatureAuditService;

    private final S124WarningHydratorService s124WarningHydratorService;

    // PISAC (spec-005 D-4): candado de exclusion mutua para impedir ejecuciones concurrentes de resign-published
    private final AtomicBoolean resignInProgress = new AtomicBoolean(false);

    @Autowired
    public SecomService(
        PingProperties pingProperties,
        S124v2Util s124v2Util,
        S100Util s100Util,
        SerieRepository serieRepository,
        WarningService warningService,
        WarningRepository warningRepository,
        S124ExchangeSetLocator s124ExchangeSetLocator,
        SecomWarningSpatialRepository secomWarningSpatialRepository,
        S100SignatureAuditService s100SignatureAuditService,
        S124WarningHydratorService s124WarningHydratorService
    ) {
        this.pingProperties = pingProperties;
        this.s124v2Util = s124v2Util;
        this.s100Util = s100Util;
        this.serieRepository = serieRepository;
        this.warningService = warningService;
        this.warningRepository = warningRepository;
        this.s124ExchangeSetLocator = s124ExchangeSetLocator;
        this.secomWarningSpatialRepository = secomWarningSpatialRepository;
        this.s100SignatureAuditService = s100SignatureAuditService;
        this.s124WarningHydratorService = s124WarningHydratorService;
    }

    SecomService(
        PingProperties pingProperties,
        S124v2Util s124v2Util,
        S100Util s100Util,
        SerieRepository serieRepository,
        WarningService warningService,
        WarningRepository warningRepository,
        S124ExchangeSetLocator s124ExchangeSetLocator,
        SecomWarningSpatialRepository secomWarningSpatialRepository
    ) {
        this(
            pingProperties,
            s124v2Util,
            s100Util,
            serieRepository,
            warningService,
            warningRepository,
            s124ExchangeSetLocator,
            secomWarningSpatialRepository,
            null,
            null
        );
    }

    private static final URL PRODUCT_SCHEMA_URL;
    private static final String PRODUCT_SCHEMA_URI = "https://registry.iho.int/productspec/list.do";
    public static final String SERVICE_VERSION = "1.0.0";
    public static final String PRODUCT_VERSION = S124FeatureCatalogue.PRODUCT_EDITION;

    static {
        try {
            PRODUCT_SCHEMA_URL = new URI(PRODUCT_SCHEMA_URI).toURL();
        } catch (MalformedURLException | URISyntaxException e) {
            throw new SecomException("Failed to init PRODUCT_SCHEMA_URL", e);
        }
    }

    // PISAC (spec-004 V11-06): respuesta JSON PingResponseObject conforme a IEC 63173-2
    public PingResponseObjectDto ping(String serviceInstanceId) throws NotFoundException {
        checkInstanceServiceExists(serviceInstanceId);
        return new PingResponseObjectDto();
    }

    public CapabilityResponseObject getCapability(String serviceInstanceId) throws NotFoundException {
        checkInstanceServiceExists(serviceInstanceId);

        // Populate the implemented SECOM interfaces
        ImplementedInterfaces implementedInterfaces = getImplementedInterfaces();

        // Start building the capability entry
        CapabilityObject capabilityObject = new CapabilityObject();
        capabilityObject.setDataProductType(SECOM_DataProductType.S124);
        capabilityObject.setContainerType(ContainerTypeEnum.S100_ExchangeSet);
        capabilityObject.setProductSchemaUrl(PRODUCT_SCHEMA_URL);

        capabilityObject.setImplementedInterfaces(implementedInterfaces);

        // Start building the capability response
        CapabilityResponseObject capabilityResponseObject = new CapabilityResponseObject();

        capabilityResponseObject.setCapability(singletonList(capabilityObject));
        capabilityObject.setServiceVersion(SERVICE_VERSION);

        // And return the Capability Response Object
        return capabilityResponseObject;
    }

    private static ImplementedInterfaces getImplementedInterfaces() {
        final ImplementedInterfaces implementedInterfaces = new ImplementedInterfaces();
        implementedInterfaces.setUpload(false);
        implementedInterfaces.setUploadLink(false);
        implementedInterfaces.setGet(true);
        implementedInterfaces.setGetByLink(false);
        // PISAC (spec-004 V11-07): habilitado descubrimiento ligero GET /v1/object/summary
        implementedInterfaces.setGetSummary(true);
        implementedInterfaces.setSubscription(false);
        implementedInterfaces.setAccess(false);
        implementedInterfaces.setEncryptionKey(false);
        return implementedInterfaces;
    }

    public void checkInstanceServiceExists(String serviceInstanceId) throws NotFoundException {
        // Check if the service instance exists
        boolean serviceInstanceIsAvailable = serieRepository.checkIfServiceInstanceIsAvailable(serviceInstanceId);
        if (!serviceInstanceIsAvailable) {
            throw new NotFoundException("Service instance " + serviceInstanceId + " does not exist");
        }
    }

    private static void deleteWorkingDirectory(Path workingDir) throws IOException {
        FileUtils.deleteDirectory(workingDir.toFile());
    }

    public String resolveS100SigningAlgorithm() {
        return Optional.ofNullable(pingProperties.getKeystore())
            .map(PingProperties.KeyStoreConfiguration::getS100)
            .map(PingProperties.S100CertificateConfiguration::getSigningAlgorithm)
            .filter(StringUtils::isNotBlank)
            .orElse(S100_SIGNING_ALGORITHM);
    }

    public DigitalSignatureAlgorithmEnum resolveSecomDigitalSignatureAlgorithm() {
        final String configured = Optional.ofNullable(pingProperties.getKeystore())
            .map(PingProperties.KeyStoreConfiguration::getSecom)
            .map(PingProperties.SECOMCertificateConfiguration::getDigitalSignatureAlgorithm)
            .filter(StringUtils::isNotBlank)
            .orElse(SECOM_DIGITAL_SIGNATURE_ALGORITHM.name());
        try {
            return DigitalSignatureAlgorithmEnum.valueOf(configured.trim().toUpperCase().replace('-', '_'));
        } catch (IllegalArgumentException ignored) {
            final DigitalSignatureAlgorithmEnum byValue = DigitalSignatureAlgorithmEnum.fromValue(configured.trim());
            if (byValue != null) {
                return byValue;
            }
            throw new SecomException("Unsupported SECOM digital signature algorithm: " + configured);
        }
    }

    public boolean resolveSecomCompressionFlag() {
        return Optional.ofNullable(pingProperties.getKeystore())
            .map(PingProperties.KeyStoreConfiguration::getSecom)
            .map(PingProperties.SECOMCertificateConfiguration::isCompressionFlag)
            .orElse(false);
    }

    public String getShomCertificateContent() throws ServiceException {
        return getCertificateContent(getShomAlias());
    }

    public String getCaCertificateContent(String caAlias) throws ServiceException {
        return getCertificateContent(caAlias);
    }

    private X509Certificate getCertificate(String alias) throws CertificateException, KeyStoreException, IOException, NoSuchAlgorithmException {
        return (X509Certificate) buildKeystore().getCertificate(alias);
    }

    public String getCertificateContent(String alias) throws ServiceException {
        try {
            final X509Certificate certificate = getCertificate(alias);
            return Base64.getEncoder().encodeToString(certificate.getEncoded());
        } catch (CertificateException | KeyStoreException | IOException | NoSuchAlgorithmException e) {
            throw new ServiceException("failed to get certificate content for alias " + alias, e);
        }
    }

    public String getSecomAlias() {
        final PingProperties.KeyStoreConfiguration trustStoreConfiguration = pingProperties.getKeystore();
        return trustStoreConfiguration.getSecom().getAliasSecom();
    }

    public String getShomAlias() {
        final PingProperties.KeyStoreConfiguration trustStoreConfiguration = pingProperties.getKeystore();
        return trustStoreConfiguration.getS100().getAliasShom();
    }

    public String getSecomCaAlias() {
        final PingProperties.KeyStoreConfiguration trustStoreConfiguration = pingProperties.getKeystore();
        return trustStoreConfiguration.getSecom().getAliasCa();
    }

    public String getS100CaAlias() {
        final PingProperties.KeyStoreConfiguration trustStoreConfiguration = pingProperties.getKeystore();
        return trustStoreConfiguration.getS100().getAliasCa();
    }

    private KeyStore buildKeystore() throws KeyStoreException, IOException, CertificateException, NoSuchAlgorithmException {
        final PingProperties.KeyStoreConfiguration trustStoreConfiguration = pingProperties.getKeystore();
        if (trustStoreConfiguration == null) {
            throw new KeyStoreException("Keystore configuration is not defined");
        }
        final KeyStore keyStore = KeyStore.getInstance(StringUtils.defaultIfBlank(trustStoreConfiguration.getType(), KEY_STORE_TYPE));
        final char[] password = trustStoreConfiguration.getPassword() != null
            ? trustStoreConfiguration.getPassword().toCharArray()
            : new char[0];
        try (InputStream in = openKeystore(trustStoreConfiguration.getPath())) {
            keyStore.load(in, password);
        }
        return keyStore;
    }

    /**
     * PISAC (spec-005): determina de forma 100 % agnostica al subjectDn si el almacen activo proviene del recurso
     * de prueba embebido en el .jar (cuando KEYSTORE_PATH esta vacio o es una ruta relativa del classpath).
     */
    public boolean isEmbeddedTestKeystore() {
        final String rawPath = pingProperties.getKeystore() == null ? null : pingProperties.getKeystore().getPath();
        if (StringUtils.isBlank(rawPath)) {
            return true;
        }
        final String trimmed = rawPath.trim();
        return !trimmed.startsWith(FILE_PREFIX) && !Path.of(trimmed).isAbsolute();
    }

    /**
     * PISAC: aviso al arrancar si se firman los datos S-124 con los certificados de prueba incluidos en el .jar
     * (públicos en el repositorio). En producción {@code KEYSTORE_PATH} debe apuntar al almacén real del servidor.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warnIfEmbeddedTestKeystore() {
        if (isEmbeddedTestKeystore()) {
            log.warn("SECOM/S-124: se usan los certificados de PRUEBA incluidos en la aplicacion. "
                + "En produccion defina KEYSTORE_PATH con el almacen real, fuera del repositorio.");
        }
    }

    /**
     * PISAC: abre el almacén de certificados.
     * <ul>
     *   <li>Ruta absoluta o con prefijo {@code file:}: archivo del servidor, fuera del repositorio (certificados reales).</li>
     *   <li>Vacía o ruta relativa: recurso del classpath, dentro del .jar (certificados autofirmados de prueba).</li>
     * </ul>
     */
    static InputStream openKeystore(String configuredPath) throws IOException {
        final String effectivePath = StringUtils.isBlank(configuredPath)
            ? DEFAULT_EMBEDDED_KEYSTORE_PATH
            : configuredPath.trim();
        final String path = StringUtils.removeStart(effectivePath, FILE_PREFIX);
        final Path filePath = Path.of(path);
        if (effectivePath.startsWith(FILE_PREFIX) || filePath.isAbsolute()) {
            final Path normalized = filePath.toAbsolutePath().normalize();
            if (!Files.isRegularFile(normalized) || !Files.isReadable(normalized)) {
                throw new IOException("No se puede leer el almacen de certificados externo");
            }
            return Files.newInputStream(normalized);
        }
        final String safePath = Path.of(FilenameUtils.getFullPath(path), FilenameUtils.getName(path)).toString();
        return new ClassPathResource(safePath).getInputStream();
    }

    /**
     * Firma directamente los bytes del archivo origen con el algoritmo JCA indicado (sin doble hash intermedio)
     * y verifica inmediatamente la firma generada contra su certificado público.
     */
    public byte[] signFileDirectly(File sourceFile, String alias, String signingAlgorithm) {
        final PrivateKey privateKey;
        final PublicKey publicKey;
        try {
            final KeyStore keyStore = buildKeystore();
            final char[] password = pingProperties.getKeystore().getPassword() != null
                ? pingProperties.getKeystore().getPassword().toCharArray()
                : new char[0];
            privateKey = (PrivateKey) keyStore.getKey(alias, password);
            final Certificate certificate = keyStore.getCertificate(alias);
            if (privateKey == null || certificate == null) {
                throw new SecomException("Key or certificate not found in keystore for alias: " + alias);
            }
            publicKey = certificate.getPublicKey();
        } catch (KeyStoreException | IOException | CertificateException | NoSuchAlgorithmException | UnrecoverableKeyException e) {
            throw new SecomException("Failed to load signing credentials for alias " + alias, e);
        }

        final byte[] fileBytes;
        try (InputStream in = Files.newInputStream(sourceFile.toPath())) {
            fileBytes = in.readAllBytes();
        } catch (IOException e) {
            throw new SecomException("Failed to read file to sign: " + sourceFile.getName(), e);
        }

        final byte[] signatureBytes = DigitalSignatureUtils.sign(fileBytes, signingAlgorithm, privateKey);
        final boolean signatureOk = DigitalSignatureUtils.verify(fileBytes, signingAlgorithm, publicKey, signatureBytes);
        if (!signatureOk) {
            throw new SecomException("Signature verification failed for " + sourceFile.getName());
        }
        return signatureBytes;
    }

    public void clean(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try {
            deleteWorkingDirectory(directory);
        } catch (IOException e) {
            log.warn("Failed to delete working directory: {}", directory.getFileName());
        }
    }

    public static void encodeBase64(File sourceFile, File targetFile) throws IOException {
        try (InputStream in = Files.newInputStream(sourceFile.toPath());
             OutputStream rawOut = Files.newOutputStream(targetFile.toPath());
             OutputStream b64Out = Base64.getEncoder().wrap(rawOut)) {
            in.transferTo(b64Out);
        }
    }

    private static void createS100DirectoriesIfNotExists(Path... s100DirPath) throws ServiceException {
        for (Path path : s100DirPath) {
            fr.shom.ping.utils.FileUtils.mkDirIfNotExists(path);
        }
    }

    // PISAC (spec-005 §3.2.A): consulta estrictamente publica X.509 de los certificados activos (sin rutas ni secretos)
    public SecomCertificatesStatusDto getCertificatesStatus() {
        final Instant nowUtc = Instant.now();
        final boolean embeddedTest = isEmbeddedTestKeystore();
        final String s100Alg = resolveS100SigningAlgorithm();
        final String secomAlg;
        try {
            secomAlg = resolveSecomDigitalSignatureAlgorithm().name();
        } catch (SecomException e) {
            return new SecomCertificatesStatusDto(
                nowUtc,
                false,
                embeddedTest,
                s100Alg,
                "INVALID",
                SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION,
                List.of()
            );
        }

        final KeyStore keyStore;
        try {
            keyStore = buildKeystore();
        } catch (Exception e) {
            log.warn("SECOM certificates-status could not open configured keystore: {}",
                AuditErrorSanitizer.sanitize(e, SecomKeystoreUnavailableException.CODE_UNAVAILABLE));
            return new SecomCertificatesStatusDto(
                nowUtc,
                false,
                embeddedTest,
                s100Alg,
                secomAlg,
                SecomKeystoreUnavailableException.CODE_UNAVAILABLE,
                List.of()
            );
        }

        final List<PublicCertificateSummaryDto> summaries = List.of(
            inspectCertificateAlias(keyStore, "S100_SIGNING", safeAlias(this::getShomAlias), nowUtc),
            inspectCertificateAlias(keyStore, "S100_CA", safeAlias(this::getS100CaAlias), nowUtc),
            inspectCertificateAlias(keyStore, "SECOM_SIGNING", safeAlias(this::getSecomAlias), nowUtc),
            inspectCertificateAlias(keyStore, "SECOM_CA", safeAlias(this::getSecomCaAlias), nowUtc)
        );

        final boolean allPresent = summaries.stream().allMatch(PublicCertificateSummaryDto::present);
        final String errorCode = allPresent ? null : SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION;
        return new SecomCertificatesStatusDto(
            nowUtc,
            allPresent,
            embeddedTest,
            s100Alg,
            secomAlg,
            errorCode,
            summaries
        );
    }

    public void generatePublishedExchangeSetFile(String targetFolder, Warning warning)
        throws IOException, ServiceException, SecomException {
        generatePublishedExchangeSetFile(targetFolder, warning, resolvePublishTriggeredBy(warning));
    }

    public void generatePublishedExchangeSetFile(String targetFolder, Warning warning, String triggeredBy)
        throws IOException, ServiceException, SecomException {
        final String ihoProducerFolderName = getIhoProducerFolderName(warning);
        final String effectiveActor = StringUtils.defaultIfBlank(triggeredBy, resolvePublishTriggeredBy(warning));
        final List<String> mandatoryLanguages = warning.getSerie().getMandatoryLanguages().stream()
            .sorted()
            .toList();

        for (String lang : mandatoryLanguages) {
            final SignedPackageMetadata metadata = generateAndPromoteSingleLanguagePackage(
                targetFolder,
                warning,
                ihoProducerFolderName,
                lang,
                SignatureOperationType.PUBLISH,
                null,
                effectiveActor
            );
            recordPublishSuccessIfConfigured(warning, lang, metadata, effectiveActor);
        }
    }

    // PISAC (spec-005 §4.3): re-firma masiva fuera de transaccion larga, con exclusion mutua 409, aislamiento por aviso y promocion atomica
    public SecomResignResultDto resignAllPublishedWarnings(String triggeredBy) {
        if (!resignInProgress.compareAndSet(false, true)) {
            throw new SecomResignConflictException();
        }
        try {
            final Instant startedAtUtc = Instant.now();
            final String effectiveActor = StringUtils.defaultIfBlank(triggeredBy, resolveAuthenticatedPrincipalOrSystem());
            final boolean embeddedTest = isEmbeddedTestKeystore();

            // Pre-flight criptografico: valida lectura, vigencia y firma en memoria antes de tocar un solo .ZIP vigente
            final SigningKeystoreSnapshot keystoreSnapshot = validateSigningKeystorePreFlight();
            final UUID batchId = UUID.randomUUID();
            final String targetFolder = pingProperties.getGeneratedS124Folder();

            final List<UUID> publishedCandidateIds = resolvePublishedWarningCandidateIds();
            int totalPublishedEvaluated = 0;
            int eligibleWarningsCount = 0;
            int skippedNonS124WarningsCount = 0;
            int packagesResignedSuccess = 0;
            int packagesFailedCount = 0;
            final List<ResignFailureItemDto> reportedFailures = new ArrayList<>();

            for (UUID warningId : publishedCandidateIds) {
                final HydratedWarningCandidate candidate = loadCandidateWarning(warningId);
                if (candidate.disposition() == CandidateDisposition.NOT_PUBLISHED) {
                    continue;
                }
                totalPublishedEvaluated++;
                if (candidate.disposition() == CandidateDisposition.SKIPPED_NON_S124) {
                    skippedNonS124WarningsCount++;
                    continue;
                }

                eligibleWarningsCount++;
                final Warning warning = candidate.warning();
                final String ihoProducerFolderName = getIhoProducerFolderName(warning);
                final List<String> mandatoryLanguages = warning.getSerie().getMandatoryLanguages().stream()
                    .sorted()
                    .toList();

                for (String lang : mandatoryLanguages) {
                    final String langIdentifier = StringUtils.equalsIgnoreCase(lang, INTERNATIONAL_LANGUAGE)
                        ? DEFAULT_LANG_IDENTIFIER_EN
                        : DEFAULT_LANG_IDENTIFIER_ES;
                    final String datasetIdentifier = buildDatasetIdentifier(warning, ihoProducerFolderName, langIdentifier);
                    final String warningFullNumber = safeFormattedFullNumber(warning, lang);
                    try {
                        final SignedPackageMetadata signed = generateAndPromoteSingleLanguagePackage(
                            targetFolder,
                            warning,
                            ihoProducerFolderName,
                            lang,
                            SignatureOperationType.RESIGN,
                            batchId,
                            effectiveActor
                        );
                        packagesResignedSuccess++;
                        recordResignSuccessIfConfigured(batchId, warning, lang, signed, effectiveActor);
                    } catch (Exception ex) {
                        packagesFailedCount++;
                        final String errorCode = classifyPackageErrorCode(ex);
                        final String sanitizedSummary = AuditErrorSanitizer.sanitize(ex, errorCode);
                        log.error("Failed to resign S-124 package {} for warning {}: {}",
                            datasetIdentifier, warning.getId(), sanitizedSummary);
                        recordResignFailureIfConfigured(
                            batchId,
                            warning,
                            warningFullNumber,
                            lang,
                            datasetIdentifier,
                            keystoreSnapshot,
                            effectiveActor,
                            errorCode,
                            sanitizedSummary
                        );
                        if (reportedFailures.size() < MAX_REPORTED_FAILURES) {
                            reportedFailures.add(new ResignFailureItemDto(
                                warning.getId(),
                                warningFullNumber,
                                lang,
                                datasetIdentifier,
                                errorCode,
                                sanitizedSummary
                            ));
                        }
                    }
                }
            }

            final Instant completedAtUtc = Instant.now();
            final long durationMs = Math.max(0L, Duration.between(startedAtUtc, completedAtUtc).toMillis());
            return new SecomResignResultDto(
                batchId,
                startedAtUtc,
                completedAtUtc,
                durationMs,
                effectiveActor,
                embeddedTest,
                totalPublishedEvaluated,
                eligibleWarningsCount,
                skippedNonS124WarningsCount,
                packagesResignedSuccess,
                packagesFailedCount,
                keystoreSnapshot.s100SerialHex(),
                keystoreSnapshot.s100SubjectDn(),
                keystoreSnapshot.s100Sha256Upper(),
                keystoreSnapshot.secomSerialHex(),
                keystoreSnapshot.secomSubjectDn(),
                keystoreSnapshot.secomSha256Upper(),
                List.copyOf(reportedFailures)
            );
        } finally {
            resignInProgress.set(false);
        }
    }

    private record SigningKeystoreSnapshot(
        String s100SerialHex,
        String s100SubjectDn,
        String s100Sha256Upper,
        String s100Algorithm,
        String secomSerialHex,
        String secomSubjectDn,
        String secomSha256Upper,
        String secomAlgorithm
    ) {
    }

    private record SignedPackageMetadata(
        String datasetIdentifier,
        String warningFullNumber,
        String gmlSha384,
        String zipSha256,
        SigningKeystoreSnapshot keystoreSnapshot
    ) {
    }

    private SignedPackageMetadata generateAndPromoteSingleLanguagePackage(
        String targetFolder,
        Warning warning,
        String ihoProducerFolderName,
        String lang,
        SignatureOperationType operationType,
        UUID batchId,
        String triggeredBy
    ) {
        final String langIdentifier = StringUtils.equalsIgnoreCase(lang, INTERNATIONAL_LANGUAGE)
            ? DEFAULT_LANG_IDENTIFIER_EN
            : DEFAULT_LANG_IDENTIFIER_ES;
        final String datasetIdentifier = buildDatasetIdentifier(warning, ihoProducerFolderName, langIdentifier);
        final String warningFullNumber = safeFormattedFullNumber(warning, lang);

        final Path targetRootNormalized = Path.of(cleanPath(targetFolder)).toAbsolutePath().normalize();
        final Path ihoProducerCodeDirPath = targetRootNormalized.resolve(ihoProducerFolderName).normalize();
        final Path warningNumberYearDirPath = ihoProducerCodeDirPath.resolve(warning.getYear().toString()).normalize();
        final Path exchangeSetRootDirPath = warningNumberYearDirPath.resolve(datasetIdentifier).normalize();
        if (!exchangeSetRootDirPath.startsWith(targetRootNormalized)) {
            throw new SecomException("Invalid target path outside S-124 root folder for dataset " + datasetIdentifier);
        }

        // Directorio temporal en el MISMO volumen que exchangeSetRootDirPath para garantizar promocion atomica ATOMIC_MOVE
        final Path stagingDir = exchangeSetRootDirPath.resolve(".staging-" + UUID.randomUUID()).normalize();
        if (!stagingDir.startsWith(exchangeSetRootDirPath)) {
            throw new SecomException("Invalid staging directory for dataset " + datasetIdentifier);
        }
        final Path s100RootDirPath = stagingDir.resolve(pingProperties.getS100RootFolderName()).normalize();
        final Path s124ExchangeSetDirPath = s100RootDirPath.resolve(pingProperties.getS124FolderName()).normalize();
        final Path datasetFilesDirPath = s124ExchangeSetDirPath.resolve(pingProperties.getDatasetFilesFolderName()).normalize();

        SigningKeystoreSnapshot snapshotForAudit = null;
        try {
            try {
                createS100DirectoriesIfNotExists(
                    targetRootNormalized,
                    ihoProducerCodeDirPath,
                    warningNumberYearDirPath,
                    exchangeSetRootDirPath,
                    stagingDir,
                    s100RootDirPath,
                    s124ExchangeSetDirPath,
                    datasetFilesDirPath
                );
            } catch (ServiceException e) {
                log.error("Failed to prepare required S-100 folders for {}", datasetIdentifier, e);
                throw new S124Exception("Failed to prepare required S-100 folders: " + e.getMessage());
            }

            snapshotForAudit = captureCurrentKeystoreSnapshotQuietly();
            final Path datasetFile = datasetFilesDirPath.resolve(String.format(DATASET_FILE_NAME_FORMAT, datasetIdentifier));

            // (1) build warning dataset file (.gml)
            try {
                s124v2Util.generateGmlDatasetFile(datasetFile.toFile(), warning, lang);
            } catch (ServiceException e) {
                log.error("Failed to generate GML dataset file for {}", datasetIdentifier, e);
                throw new S124Exception("Failed to generate GML dataset file " + e.getMessage());
            }
            final String gmlSha384 = computeFileDigestHexLower(datasetFile, "SHA-384");

            // (2) sign dataset file directly (S-100 Part 15: Base64 of raw ASN.1 DER signature over .gml bytes)
            final String s100SigningAlgorithm = resolveS100SigningAlgorithm();
            final byte[] datasetSignatureBytes = signFileDirectly(datasetFile.toFile(), getShomAlias(), s100SigningAlgorithm);
            final String datasetSignatureBase64 = Base64.getEncoder().encodeToString(datasetSignatureBytes);

            // (3) build catalog exchange set (CATALOG.XML)
            final Path catalogFile = s100RootDirPath.resolve(CATALOG_XML_FILENAME);
            final Path catalogSignFile = s100RootDirPath.resolve(CATALOG_SIGN_FILENAME);

            final String shomCertificate;
            try {
                shomCertificate = getShomCertificateContent();
            } catch (SecomException | ServiceException e) {
                log.error("Failed to get S-100 signing certificate content", e);
                throw new SecomException("Failed to get S-100 signing certificate content", e);
            }

            final String caCertificate;
            try {
                caCertificate = getCaCertificateContent(getS100CaAlias());
            } catch (SecomException | ServiceException e) {
                log.error("Failed to get S-100 CA certificate content", e);
                throw new SecomException("Failed to get S-100 CA certificate content", e);
            }

            final String datasetFileRelativePath =
                "file:/" + s100RootDirPath.relativize(datasetFile).toString().replace('\\', '/');

            try {
                s100Util.generateCatalogExchangeSetFile(
                    catalogFile.toFile(),
                    getShomAlias(),
                    shomCertificate,
                    getS100CaAlias(),
                    caCertificate,
                    LocalDate.now(ZoneOffset.UTC),
                    singletonList(datasetFileRelativePath),
                    datasetSignatureBase64,
                    pingProperties.getShomOrganizationInfo()
                );
            } catch (ServiceException e) {
                log.error("Failed to generate exchange set xml catalog for {}", datasetIdentifier, e);
                throw new SecomException("Failed to generate exchange set xml catalog", e);
            }

            // (4) sign CATALOG.XML directly and write CATALOG.SIGN (StandaloneDigitalSignature XML per S-100 Part 15)
            final byte[] catalogSignatureBytes = signFileDirectly(catalogFile.toFile(), getShomAlias(), s100SigningAlgorithm);
            final String catalogSignatureBase64 = Base64.getEncoder().encodeToString(catalogSignatureBytes);
            try {
                s100Util.generateCatalogStandaloneSignatureFile(
                    catalogSignFile.toFile(),
                    CATALOG_XML_FILENAME,
                    getShomAlias(),
                    shomCertificate,
                    getS100CaAlias(),
                    caCertificate,
                    catalogSignatureBase64
                );
            } catch (ServiceException e) {
                log.error("Failed to generate CATALOG.SIGN standalone signature for {}", datasetIdentifier, e);
                throw new SecomException("Failed to generate CATALOG.SIGN standalone signature", e);
            }

            // (5) create temporary ZIP file inside stagingDir
            final Path stagingZipFile = stagingDir.resolve(datasetIdentifier + ZIP_EXT + ".tmp");
            try {
                ZipUtil.zipDirectory(
                    s100RootDirPath.toString(),
                    stagingZipFile.toString(),
                    pingProperties.getS100RootFolderName()
                );
            } catch (ServiceException e) {
                log.error("Failed to zip S-100 directory for {}", datasetIdentifier, e);
                throw new SecomException("Failed to zip S-100 directory", e);
            }
            final String zipSha256 = computeFileDigestHexLower(stagingZipFile, "SHA-256");

            // (6) encode temporary zip file to base64 with try-with-resources
            final Path stagingZipBase64File = stagingDir.resolve(datasetIdentifier + ZIP_BASE_64_EXT + ".tmp");
            try {
                encodeBase64(stagingZipFile.toFile(), stagingZipBase64File.toFile());
            } catch (IOException e) {
                log.error("Failed to encode zip file to base64 for {}", datasetIdentifier, e);
                throw new SecomException("Failed to encode zip file to base64", e);
            }

            // (7) sign raw .ZIP bytes directly per IEC 63173-2 and write temporary Hex signature with try-with-resources
            final DigitalSignatureAlgorithmEnum secomAlgorithm = resolveSecomDigitalSignatureAlgorithm();
            final byte[] zipSignatureBytes = signFileDirectly(
                stagingZipFile.toFile(),
                getSecomAlias(),
                secomAlgorithm.getValue()
            );
            final Path stagingSignHexFile = stagingDir.resolve(datasetIdentifier + SIGN_HEX_EXT + ".tmp");
            final byte[] hexBytes = DatatypeConverter.printHexBinary(zipSignatureBytes).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = Files.newOutputStream(stagingSignHexFile)) {
                out.write(hexBytes);
            } catch (IOException e) {
                log.error("Failed to write SECOM hex signature file for {}", datasetIdentifier, e);
                throw new SecomException("Failed to write SECOM hex signature file", e);
            }

            // (8) promote all closed staging files atomically to final destination in the same volume
            final Path finalZipFile = exchangeSetRootDirPath.resolve(datasetIdentifier + ZIP_EXT);
            final Path finalSignHexFile = exchangeSetRootDirPath.resolve(datasetIdentifier + SIGN_HEX_EXT);
            final Path finalZipBase64File = exchangeSetRootDirPath.resolve(datasetIdentifier + ZIP_BASE_64_EXT);
            try {
                atomicPromote(stagingZipFile, finalZipFile);
                atomicPromote(stagingSignHexFile, finalSignHexFile);
                atomicPromote(stagingZipBase64File, finalZipBase64File);
            } catch (IOException e) {
                log.error("Failed atomic promotion of S-124 artifacts for {}", datasetIdentifier, e);
                throw new SecomException("Failed atomic promotion of S-124 artifacts", e);
            }

            final SigningKeystoreSnapshot resolvedSnapshot = snapshotForAudit != null
                ? snapshotForAudit
                : buildFallbackSnapshot();
            return new SignedPackageMetadata(
                datasetIdentifier,
                warningFullNumber,
                gmlSha384,
                zipSha256,
                resolvedSnapshot
            );
        } catch (RuntimeException ex) {
            if (operationType == SignatureOperationType.PUBLISH) {
                final String errorCode = classifyPackageErrorCode(ex);
                final String sanitizedSummary = AuditErrorSanitizer.sanitize(ex, errorCode);
                recordPublishFailureIfConfigured(
                    warning,
                    warningFullNumber,
                    lang,
                    datasetIdentifier,
                    snapshotForAudit != null ? snapshotForAudit : buildFallbackSnapshot(),
                    triggeredBy,
                    errorCode,
                    sanitizedSummary
                );
            }
            throw ex;
        } finally {
            // (9) always remove staging directory (including S100_ROOT and any .tmp remnants)
            clean(stagingDir);
        }
    }

    private static void atomicPromote(Path sourceTmp, Path targetFinal) throws IOException {
        try {
            Files.move(sourceTmp, targetFinal, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(sourceTmp, targetFinal, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String computeFileDigestHexLower(Path file, String algorithm) {
        try {
            final MessageDigest digest = MessageDigest.getInstance(algorithm);
            final byte[] buffer = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | IOException e) {
            throw new SecomException("Failed to compute " + algorithm + " digest for " + file.getFileName(), e);
        }
    }

    private SigningKeystoreSnapshot validateSigningKeystorePreFlight() {
        final String s100Alg = resolveS100SigningAlgorithm();
        final DigitalSignatureAlgorithmEnum secomAlg;
        try {
            secomAlg = resolveSecomDigitalSignatureAlgorithm();
        } catch (SecomException e) {
            throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION, e);
        }

        final KeyStore keyStore;
        try {
            keyStore = buildKeystore();
        } catch (Exception e) {
            log.error("SECOM resign pre-flight failed opening keystore: {}",
                AuditErrorSanitizer.sanitize(e, SecomKeystoreUnavailableException.CODE_UNAVAILABLE));
            throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_UNAVAILABLE, e);
        }

        try {
            final char[] password = pingProperties.getKeystore().getPassword() != null
                ? pingProperties.getKeystore().getPassword().toCharArray()
                : new char[0];
            final String s100Alias = getShomAlias();
            final String s100CaAlias = getS100CaAlias();
            final String secomAlias = getSecomAlias();
            final String secomCaAlias = getSecomCaAlias();

            final Certificate s100CertRaw = keyStore.getCertificate(s100Alias);
            final Certificate s100CaRaw = keyStore.getCertificate(s100CaAlias);
            final Certificate secomCertRaw = keyStore.getCertificate(secomAlias);
            final Certificate secomCaRaw = keyStore.getCertificate(secomCaAlias);
            final PrivateKey s100Key = (PrivateKey) keyStore.getKey(s100Alias, password);
            final PrivateKey secomKey = (PrivateKey) keyStore.getKey(secomAlias, password);

            if (!(s100CertRaw instanceof X509Certificate s100Cert)
                || !(s100CaRaw instanceof X509Certificate)
                || !(secomCertRaw instanceof X509Certificate secomCert)
                || !(secomCaRaw instanceof X509Certificate)
                || s100Key == null
                || secomKey == null) {
                throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION);
            }

            final Date nowDate = Date.from(Instant.now());
            s100Cert.checkValidity(nowDate);
            secomCert.checkValidity(nowDate);

            final byte[] s100ProbeSig = DigitalSignatureUtils.sign(KEYSTORE_PREFLIGHT_PROBE_BYTES, s100Alg, s100Key);
            if (!DigitalSignatureUtils.verify(KEYSTORE_PREFLIGHT_PROBE_BYTES, s100Alg, s100Cert.getPublicKey(), s100ProbeSig)) {
                throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION);
            }
            final byte[] secomProbeSig = DigitalSignatureUtils.sign(
                KEYSTORE_PREFLIGHT_PROBE_BYTES,
                secomAlg.getValue(),
                secomKey
            );
            if (!DigitalSignatureUtils.verify(
                KEYSTORE_PREFLIGHT_PROBE_BYTES,
                secomAlg.getValue(),
                secomCert.getPublicKey(),
                secomProbeSig
            )) {
                throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION);
            }

            return new SigningKeystoreSnapshot(
                formatSerialHex(s100Cert),
                formatSubjectDn(s100Cert),
                computeCertSha256Upper(s100Cert),
                s100Alg,
                formatSerialHex(secomCert),
                formatSubjectDn(secomCert),
                computeCertSha256Upper(secomCert),
                secomAlg.name()
            );
        } catch (SecomKeystoreUnavailableException e) {
            throw e;
        } catch (Exception e) {
            log.error("SECOM resign pre-flight failed validating certificates/keys: {}",
                AuditErrorSanitizer.sanitize(e, SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION));
            throw new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_INVALID_CONFIGURATION, e);
        }
    }

    private SigningKeystoreSnapshot captureCurrentKeystoreSnapshotQuietly() {
        try {
            final KeyStore keyStore = buildKeystore();
            final X509Certificate s100Cert = (X509Certificate) keyStore.getCertificate(getShomAlias());
            final X509Certificate secomCert = (X509Certificate) keyStore.getCertificate(getSecomAlias());
            if (s100Cert == null || secomCert == null) {
                return buildFallbackSnapshot();
            }
            return new SigningKeystoreSnapshot(
                formatSerialHex(s100Cert),
                formatSubjectDn(s100Cert),
                computeCertSha256Upper(s100Cert),
                resolveS100SigningAlgorithm(),
                formatSerialHex(secomCert),
                formatSubjectDn(secomCert),
                computeCertSha256Upper(secomCert),
                resolveSecomDigitalSignatureAlgorithm().name()
            );
        } catch (Exception ignored) {
            return buildFallbackSnapshot();
        }
    }

    private SigningKeystoreSnapshot buildFallbackSnapshot() {
        String secomAlgName = SECOM_DIGITAL_SIGNATURE_ALGORITHM.name();
        try {
            secomAlgName = resolveSecomDigitalSignatureAlgorithm().name();
        } catch (Exception ignored) {
            // Conserva valor por defecto seguro para la fila de auditoria FAILED
        }
        return new SigningKeystoreSnapshot(
            null,
            null,
            null,
            resolveS100SigningAlgorithm(),
            null,
            null,
            null,
            secomAlgName
        );
    }

    private List<UUID> resolvePublishedWarningCandidateIds() {
        if (s124WarningHydratorService != null) {
            return s124WarningHydratorService.findPublishedWarningSnapshotIds();
        }
        return warningRepository.findByStatus(PUBLISHED).stream()
            .map(Warning::getId)
            .filter(Objects::nonNull)
            .toList();
    }

    private HydratedWarningCandidate loadCandidateWarning(UUID warningId) {
        if (s124WarningHydratorService != null) {
            return s124WarningHydratorService.loadHydratedS124WarningIfEligible(warningId);
        }
        return warningRepository.findById(warningId)
            .map(warning -> {
                if (warning.getStatus() != PUBLISHED) {
                    return HydratedWarningCandidate.notPublished();
                }
                return S124WarningHydratorService.isS124ResignEligible(warning)
                    ? HydratedWarningCandidate.eligible(warning)
                    : HydratedWarningCandidate.skippedNonS124();
            })
            .orElseGet(HydratedWarningCandidate::notPublished);
    }

    private void recordPublishSuccessIfConfigured(
        Warning warning,
        String lang,
        SignedPackageMetadata signed,
        String triggeredBy
    ) {
        if (s100SignatureAuditService == null || warning.getId() == null) {
            return;
        }
        s100SignatureAuditService.recordPublishSuccess(buildAuditEntry(
            null,
            warning.getId(),
            signed.warningFullNumber(),
            lang,
            signed.datasetIdentifier(),
            SignatureOperationType.PUBLISH,
            SignatureAuditStatus.SUCCESS,
            signed.gmlSha384(),
            signed.zipSha256(),
            signed.keystoreSnapshot(),
            triggeredBy,
            null,
            null
        ));
    }

    private void recordPublishFailureIfConfigured(
        Warning warning,
        String warningFullNumber,
        String lang,
        String datasetIdentifier,
        SigningKeystoreSnapshot snapshot,
        String triggeredBy,
        String errorCode,
        String errorSummary
    ) {
        if (s100SignatureAuditService == null || warning.getId() == null) {
            return;
        }
        try {
            s100SignatureAuditService.recordPublishFailure(buildAuditEntry(
                null,
                warning.getId(),
                warningFullNumber,
                lang,
                datasetIdentifier,
                SignatureOperationType.PUBLISH,
                SignatureAuditStatus.FAILED,
                null,
                null,
                snapshot,
                triggeredBy,
                errorCode,
                errorSummary
            ));
        } catch (Exception auditEx) {
            log.warn("Could not persist PUBLISH FAILED audit row for dataset {}: {}",
                datasetIdentifier, AuditErrorSanitizer.sanitize(auditEx, "audit-persist-failed"));
        }
    }

    private void recordResignSuccessIfConfigured(
        UUID batchId,
        Warning warning,
        String lang,
        SignedPackageMetadata signed,
        String triggeredBy
    ) {
        if (s100SignatureAuditService == null || warning.getId() == null) {
            return;
        }
        s100SignatureAuditService.recordResignEntry(buildAuditEntry(
            batchId,
            warning.getId(),
            signed.warningFullNumber(),
            lang,
            signed.datasetIdentifier(),
            SignatureOperationType.RESIGN,
            SignatureAuditStatus.SUCCESS,
            signed.gmlSha384(),
            signed.zipSha256(),
            signed.keystoreSnapshot(),
            triggeredBy,
            null,
            null
        ));
    }

    private void recordResignFailureIfConfigured(
        UUID batchId,
        Warning warning,
        String warningFullNumber,
        String lang,
        String datasetIdentifier,
        SigningKeystoreSnapshot snapshot,
        String triggeredBy,
        String errorCode,
        String errorSummary
    ) {
        if (s100SignatureAuditService == null || warning.getId() == null) {
            return;
        }
        try {
            s100SignatureAuditService.recordResignEntry(buildAuditEntry(
                batchId,
                warning.getId(),
                warningFullNumber,
                lang,
                datasetIdentifier,
                SignatureOperationType.RESIGN,
                SignatureAuditStatus.FAILED,
                null,
                null,
                snapshot,
                triggeredBy,
                errorCode,
                errorSummary
            ));
        } catch (Exception auditEx) {
            log.warn("Could not persist RESIGN FAILED audit row for dataset {}: {}",
                datasetIdentifier, AuditErrorSanitizer.sanitize(auditEx, "audit-persist-failed"));
        }
    }

    private static S100SignatureAuditLog buildAuditEntry(
        UUID batchId,
        UUID warningId,
        String warningFullNumber,
        String lang,
        String datasetIdentifier,
        SignatureOperationType operationType,
        SignatureAuditStatus status,
        String gmlSha384,
        String zipSha256,
        SigningKeystoreSnapshot snapshot,
        String triggeredBy,
        String errorCode,
        String errorSummary
    ) {
        return S100SignatureAuditLog.builder()
            .id(UUID.randomUUID())
            .batchId(batchId)
            .signedAtUtc(Instant.now())
            .warningId(warningId)
            .warningFullNumber(StringUtils.truncate(warningFullNumber, 128))
            .language(lang)
            .datasetIdentifier(datasetIdentifier)
            .operationType(operationType)
            .status(status)
            .gmlSha384(gmlSha384)
            .zipSha256(zipSha256)
            .s100CertSerial(snapshot.s100SerialHex())
            .s100CertSubject(StringUtils.truncate(snapshot.s100SubjectDn(), 512))
            .s100CertSha256(snapshot.s100Sha256Upper())
            .secomCertSerial(snapshot.secomSerialHex())
            .secomCertSubject(StringUtils.truncate(snapshot.secomSubjectDn(), 512))
            .secomCertSha256(snapshot.secomSha256Upper())
            .s100SigningAlgorithm(snapshot.s100Algorithm())
            .secomSigningAlgorithm(snapshot.secomAlgorithm())
            .triggeredBy(StringUtils.truncate(StringUtils.defaultIfBlank(triggeredBy, "SYSTEM"), 255))
            .errorCode(errorCode)
            .errorSummary(StringUtils.truncate(errorSummary, 255))
            .build();
    }

    private static String classifyPackageErrorCode(Throwable ex) {
        if (ex instanceof S124Exception) {
            return "s124.gml.generation-failed";
        }
        final String msg = StringUtils.defaultString(ex.getMessage()).toLowerCase(Locale.ROOT);
        if (msg.contains("catalog")) {
            return "s100.catalog.generation-failed";
        }
        if (msg.contains("zip") || msg.contains("base64")) {
            return "secom.zip.packaging-failed";
        }
        if (msg.contains("atomic") || msg.contains("promote")) {
            return "secom.atomic-promote.failed";
        }
        return "s100.signature.failed";
    }

    private static String resolvePublishTriggeredBy(Warning warning) {
        final String fromSecurityContext = resolveAuthenticatedPrincipalOrNull();
        if (StringUtils.isNotBlank(fromSecurityContext)) {
            return fromSecurityContext;
        }
        if (warning != null && warning.getApprovedBy() != null && StringUtils.isNotBlank(warning.getApprovedBy().getEmail())) {
            return warning.getApprovedBy().getEmail();
        }
        if (warning != null && warning.getLastUpdateUser() != null && StringUtils.isNotBlank(warning.getLastUpdateUser().getEmail())) {
            return warning.getLastUpdateUser().getEmail();
        }
        return "SYSTEM";
    }

    private static String resolveAuthenticatedPrincipalOrSystem() {
        return StringUtils.defaultIfBlank(resolveAuthenticatedPrincipalOrNull(), "SYSTEM");
    }

    private static String resolveAuthenticatedPrincipalOrNull() {
        final Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return StringUtils.trimToNull(auth.getName());
    }

    private static String safeFormattedFullNumber(Warning warning, String lang) {
        try {
            return S124v2Util.formatWarningFullNumberByLanguage(lang, warning);
        } catch (Exception ignored) {
            return warning != null ? warning.formattedWarningFullNumber() : null;
        }
    }

    private static String safeAlias( java.util.function.Supplier<String> supplier) {
        try {
            return supplier.get();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static PublicCertificateSummaryDto inspectCertificateAlias(
        KeyStore keyStore,
        String role,
        String alias,
        Instant nowUtc
    ) {
        if (StringUtils.isBlank(alias)) {
            return new PublicCertificateSummaryDto(
                role, "", false, null, null, null, null, null, null, null, null,
                CertificateValidityStatus.MISSING, null
            );
        }
        try {
            final Certificate rawCert = keyStore.getCertificate(alias);
            if (!(rawCert instanceof X509Certificate cert)) {
                return new PublicCertificateSummaryDto(
                    role, alias, false, null, null, null, null, null, null, null, null,
                    CertificateValidityStatus.MISSING, null
                );
            }
            final Instant notBeforeUtc = cert.getNotBefore().toInstant();
            final Instant notAfterUtc = cert.getNotAfter().toInstant();
            final long daysUntilExpiration = ChronoUnit.DAYS.between(nowUtc, notAfterUtc);
            final CertificateValidityStatus status;
            if (nowUtc.isBefore(notBeforeUtc)) {
                status = CertificateValidityStatus.NOT_YET_VALID;
            } else if (nowUtc.isAfter(notAfterUtc)) {
                status = CertificateValidityStatus.EXPIRED;
            } else if (!notAfterUtc.isAfter(nowUtc.plus(EXPIRING_SOON_THRESHOLD_DAYS, ChronoUnit.DAYS))) {
                status = CertificateValidityStatus.EXPIRING_SOON;
            } else {
                status = CertificateValidityStatus.VALID;
            }
            return new PublicCertificateSummaryDto(
                role,
                alias,
                true,
                formatSubjectDn(cert),
                cert.getIssuerX500Principal().getName(X500Principal.RFC2253),
                formatSerialHex(cert),
                notBeforeUtc,
                notAfterUtc,
                cert.getSigAlgName(),
                describePublicKeyAlgorithm(cert.getPublicKey()),
                computeCertSha256Upper(cert),
                status,
                daysUntilExpiration
            );
        } catch (KeyStoreException | CertificateEncodingException e) {
            return new PublicCertificateSummaryDto(
                role, alias, false, null, null, null, null, null, null, null, null,
                CertificateValidityStatus.MISSING, null
            );
        }
    }

    private static String formatSerialHex(X509Certificate cert) {
        return cert.getSerialNumber().toString(16).toUpperCase(Locale.ROOT);
    }

    private static String formatSubjectDn(X509Certificate cert) {
        return cert.getSubjectX500Principal().getName(X500Principal.RFC2253);
    }

    private static String computeCertSha256Upper(X509Certificate cert) throws CertificateEncodingException {
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().withUpperCase().formatHex(md.digest(cert.getEncoded()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static String describePublicKeyAlgorithm(PublicKey publicKey) {
        if (publicKey == null) {
            return null;
        }
        if (publicKey instanceof ECPublicKey ecPublicKey && ecPublicKey.getParams() != null) {
            return publicKey.getAlgorithm() + " (" + ecPublicKey.getParams().getOrder().bitLength() + " bits)";
        }
        if (publicKey instanceof RSAKey rsaKey && rsaKey.getModulus() != null) {
            return publicKey.getAlgorithm() + " (" + rsaKey.getModulus().bitLength() + " bits)";
        }
        return publicKey.getAlgorithm();
    }

    private static String buildDatasetIdentifier(Warning warning, String ihoProducerFolderName, String langIdentifier) {
        // PISAC: una sola fuente para el nombre del paquete (ver S124ExchangeSetLocator)
        return S124ExchangeSetLocator.buildDatasetIdentifier(warning, ihoProducerFolderName, langIdentifier);
    }

    // PISAC (spec-004 V11-07/V11-08): descubrimiento ligero SECOM v1 con filtrado espacial PostGIS (EPSG:4326) y temporal UTC
    public GetSummaryResponseObjectDto getSummary(String serviceInstanceId, SecomSummarySearchCriteria searchCriteria)
        throws NotFoundException, BadRequestException, ForbiddenException {
        final SecomSummarySearchCriteria criteria = searchCriteria != null ? searchCriteria : new SecomSummarySearchCriteria();
        final ValidatedSecomFilters filters = validateAndParseFilters(criteria, false, null);

        checkInstanceServiceExists(serviceInstanceId);
        final Serie serie = getSerieFromServiceInstanceId(serviceInstanceId);

        final SecomFilteredWarningsPage filteredPage = queryFilteredWarnings(
            serie,
            null,
            filters.normalizedWkt4326(),
            filters.validFrom(),
            filters.validTo(),
            filters.secomPageRequest(),
            filters.secomPageSizeRequest()
        );

        final String lang = getLang(serviceInstanceId);
        final List<String> errorTexts = new ArrayList<>();
        final List<SummaryObject> summaries = filteredPage.warnings().stream()
            .map(warning -> buildSummaryObject(warning, lang, errorTexts))
            .toList();

        final PaginationObject paginationObject = new PaginationObject();
        paginationObject.setMaxItemsPerPage(filters.maxPageSize());
        paginationObject.setTotalItems(filteredPage.totalItems());

        final GetSummaryResponseObjectDto response = new GetSummaryResponseObjectDto();
        response.setSummaryObject(summaries);
        response.setPagination(paginationObject);
        response.setResponseText(errorTexts.isEmpty() ? null : String.join(";", errorTexts));
        return response;
    }

    public GetResponseObjectDto getResponseObject(String serviceInstanceId, SecomGetResponseObjectSearchCriteria searchCriteria)
        throws NotFoundException, BadRequestException, ForbiddenException {
        final SecomGetResponseObjectSearchCriteria criteria =
            searchCriteria != null ? searchCriteria : new SecomGetResponseObjectSearchCriteria();
        final UUID dataReference = criteria.getDataReference();
        final ValidatedSecomFilters filters = validateAndParseFilters(criteria, dataReference != null, dataReference);

        checkInstanceServiceExists(serviceInstanceId);
        final Serie serie = getSerieFromServiceInstanceId(serviceInstanceId);

        final List<Warning> warnings = new ArrayList<>();
        final int totalItems;

        if (dataReference != null) {
            final Warning singleWarning = getWarning(serviceInstanceId, dataReference);
            if (filters.hasSpatialOrTemporalFilter()) {
                final SecomFilteredWarningsPage filteredSingle = queryFilteredWarnings(
                    serie,
                    dataReference,
                    filters.normalizedWkt4326(),
                    filters.validFrom(),
                    filters.validTo(),
                    filters.secomPageRequest(),
                    1
                );
                warnings.addAll(filteredSingle.warnings());
            } else if (filters.secomPageRequest() >= 1) {
                warnings.add(singleWarning);
            }
            totalItems = -1;
        } else {
            final SecomFilteredWarningsPage filteredPage = queryFilteredWarnings(
                serie,
                null,
                filters.normalizedWkt4326(),
                filters.validFrom(),
                filters.validTo(),
                filters.secomPageRequest(),
                filters.secomPageSizeRequest()
            );
            warnings.addAll(filteredPage.warnings());
            totalItems = filteredPage.totalItems();
        }

        final List<DataResponseObject> allObjectsReturned = getDataObjects(warnings, serviceInstanceId);

        // filter list to remove AN with errors (i.e. zip or signature not found)
        final Predicate<DataResponseObject> dataResponseObjectPredicateWithError = SecomService::hasExchangeSetLoadError;
        final List<DataResponseObject> objectsReturned = allObjectsReturned.stream()
            .filter(dataResponseObjectPredicateWithError.negate())
            .toList();

        final List<DataResponseObject> errorsFound = allObjectsReturned.stream()
            .filter(dataResponseObjectPredicateWithError)
            .toList();

        // Create a pagination object
        final PaginationObject paginationObject = new PaginationObject();
        // must always be set to maxPageSize
        paginationObject.setMaxItemsPerPage(filters.maxPageSize());
        paginationObject.setTotalItems(dataReference != null ? objectsReturned.size() : totalItems);

        final GetResponseObjectDto responseObject = new GetResponseObjectDto();
        responseObject.setDataResponseObject(objectsReturned);
        responseObject.setPagination(paginationObject);

        // send the list of AN
        responseObject.setResponseText(
            errorsFound.isEmpty() ? null : errorsFound.stream().map(SecomService::extractExchangeSetErrorText).collect(Collectors.joining(";"))
        );

        return responseObject;
    }

    public record ValidatedSecomFilters(
        String normalizedWkt4326,
        Instant validFrom,
        Instant validTo,
        int secomPageRequest,
        int secomPageSizeRequest,
        int maxPageSize
    ) {
        public boolean hasSpatialOrTemporalFilter() {
            return normalizedWkt4326 != null || validFrom != null || validTo != null;
        }
    }

    public static ValidatedSecomFilters validateSearchCriteria(
        SecomSummarySearchCriteria criteria,
        UUID dataReference,
        PingProperties properties
    ) throws BadRequestException {
        final SecomSummarySearchCriteria safeCriteria = criteria != null ? criteria : new SecomSummarySearchCriteria();
        return validateAndParseFilters(safeCriteria, dataReference != null, dataReference, properties);
    }

    private ValidatedSecomFilters validateAndParseFilters(
        SecomSummarySearchCriteria criteria,
        boolean hasDataReference,
        UUID dataReference
    ) throws BadRequestException {
        return validateAndParseFilters(criteria, hasDataReference, dataReference, this.pingProperties);
    }

    private static ValidatedSecomFilters validateAndParseFilters(
        SecomSummarySearchCriteria criteria,
        boolean hasDataReference,
        UUID dataReference,
        PingProperties properties
    ) throws BadRequestException {
        if (criteria.getContainerType() != null
            && criteria.getContainerType() != ContainerTypeEnum.S100_ExchangeSet.getValue()) {
            throw new BadRequestException(
                "Wrong required parameter value: containerType. Has: " + criteria.getContainerType()
                    + " instead of " + ContainerTypeEnum.S100_ExchangeSet.getValue()
                    + ". Only S100_ExchangeSet is supported."
            );
        }

        if (criteria.getDataProductType() != null && criteria.getDataProductType() != SECOM_DataProductType.S124) {
            throw new BadRequestException("Wrong required parameter value: dataProductType S124 only is supported.");
        }

        if (StringUtils.isNotEmpty(criteria.getProductVersion()) && !PRODUCT_VERSION.equals(criteria.getProductVersion())) {
            throw new BadRequestException(
                "Wrong required parameter value: productVersion. Only %s is supported.".formatted(PRODUCT_VERSION)
            );
        }

        validateUnlocode(criteria.getUnlocode());

        if (hasDataReference && dataReference != null && criteria.getPage() != null && criteria.getPage() != 1) {
            throw new BadRequestException("Wrong required parameter value: page. Should be 1 when dataReference is present.");
        }

        final int maxPageSize = ofNullable(properties).map(PingProperties::getSecomPageSizeMax).orElse(DEFAULT_SECOM_PAGE_SIZE_MAX);
        final int secomPageRequest = ofNullable(criteria.getPage()).orElse(1);
        if (secomPageRequest < 0) {
            throw new BadRequestException("Wrong required parameter value: page. Should be >= 0.");
        }

        if (criteria.getPageSize() != null && (criteria.getPageSize() < 1 || criteria.getPageSize() > maxPageSize)) {
            throw new BadRequestException(
                "Wrong required parameter value: pageSize. Should be in closed range: [1, " + maxPageSize + "]."
            );
        }
        final int secomPageSizeRequest = ofNullable(criteria.getPageSize())
            .orElse(hasDataReference ? 1 : maxPageSize);

        final int maxWktLength = ofNullable(properties).map(PingProperties::getSecomMaxWktLength)
            .orElse(SecomGeometryValidator.DEFAULT_MAX_WKT_LENGTH);
        final int maxWktVertices = ofNullable(properties).map(PingProperties::getSecomMaxWktVertices)
            .orElse(SecomGeometryValidator.DEFAULT_MAX_WKT_VERTICES);
        final String normalizedWkt4326 =
            SecomGeometryValidator.validateAndNormalizeWkt4326(criteria.getGeometry(), maxWktLength, maxWktVertices);

        final Instant validFrom = SecomTemporalFilterParser.parseIso8601Utc("validFrom", criteria.getValidFrom());
        final Instant validTo = SecomTemporalFilterParser.parseIso8601Utc("validTo", criteria.getValidTo());
        SecomTemporalFilterParser.validateRange(validFrom, validTo);

        return new ValidatedSecomFilters(
            normalizedWkt4326,
            validFrom,
            validTo,
            secomPageRequest,
            secomPageSizeRequest,
            maxPageSize
        );
    }

    private static void validateUnlocode(String rawUnlocode) throws BadRequestException {
        if (rawUnlocode == null || rawUnlocode.isEmpty()) {
            return;
        }
        final String trimmed = rawUnlocode.trim();
        if (trimmed.isEmpty() || !UNLOCODE_PATTERN.matcher(trimmed).matches()) {
            throw new BadRequestException(
                "Wrong parameter value: unlocode must match 5 uppercase ASCII letters [A-Z]{5}."
            );
        }
        // PISAC (spec-004 D-3): PISAC no mapea códigos portuarios UN/LOCODE en S-124; rechazo explícito sin falsos positivos
        throw new BadRequestException(
            "Unsupported parameter: unlocode filtering is not supported for S-124 navigational warnings; use geometry (WKT EPSG:4326) instead."
        );
    }

    private SecomFilteredWarningsPage queryFilteredWarnings(
        Serie serie,
        UUID dataReference,
        String normalizedWkt4326,
        Instant validFrom,
        Instant validTo,
        int secomPageRequest,
        int secomPageSizeRequest
    ) {
        if (secomWarningSpatialRepository != null) {
            return secomWarningSpatialRepository.findPublishedWarnings(
                serie.getId(),
                dataReference,
                normalizedWkt4326,
                validFrom,
                validTo,
                secomPageRequest,
                secomPageSizeRequest
            );
        }
        final List<Warning> fallbackWarnings = secomPageRequest >= 1
            ? getPublishedWarningsInSerie(serie, secomPageRequest - 1, secomPageSizeRequest)
            : List.of();
        final int fallbackTotal = warningRepository.countByStatusAndSerie(PUBLISHED, serie);
        return new SecomFilteredWarningsPage(fallbackWarnings, fallbackTotal);
    }

    private SummaryObject buildSummaryObject(Warning warning, String lang, List<String> errorTexts) {
        final String ihoProducerFolderName = getIhoProducerFolderName(warning);
        final String datasetIdentifier = buildDatasetIdentifier(
            warning,
            ihoProducerFolderName,
            S124ExchangeSetLocator.langIdentifier(lang)
        );
        final Path basePath = getExchangeSetFullpath(warning, lang);
        final Path zipPath = Path.of(basePath.toString() + ZIP_EXT);
        final Path signHexPath = Path.of(basePath.toString() + SIGN_HEX_EXT);

        final SummaryObjectDto summary = new SummaryObjectDto();
        summary.setDataReference(warning.getId());
        summary.setDataProtection(Boolean.FALSE);
        summary.setDataCompression(resolveSecomCompressionFlag());
        summary.setContainerType(ContainerTypeEnum.S100_ExchangeSet);
        summary.setDataProductType(SECOM_DataProductType.S124);
        summary.setInfo_identifier(datasetIdentifier);
        summary.setInfo_name(S124v2Util.formatWarningFullNumberByLanguage(lang, warning));
        summary.setInfo_description(resolveLocalizedTitle(warning, lang));
        summary.setInfo_productVersion(PRODUCT_VERSION);

        final Instant lastModified = resolveLastModifiedInstant(warning);
        if (lastModified != null) {
            summary.setInfo_lastModifiedDate(
                LocalDateTime.ofInstant(lastModified.truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC)
            );
        }

        if (Files.isRegularFile(zipPath) && Files.isRegularFile(signHexPath)) {
            try {
                summary.setInfo_size(Files.size(zipPath));
                summary.setInfo_status(InfoStatusEnum.PRESENT.getValue());
            } catch (IOException e) {
                summary.setInfo_status(InfoStatusEnum.ERROR.getValue());
                errorTexts.add("ERROR for " + warning.formattedWarningFullNumber() + " with id " + warning.getId());
                log.error("Failed to read S-124 ZIP size for warning {} ({})", warning.formattedWarningFullNumber(), warning.getId(), e);
            }
        } else {
            summary.setInfo_status(InfoStatusEnum.ERROR.getValue());
            errorTexts.add("ERROR for " + warning.formattedWarningFullNumber() + " with id " + warning.getId());
            log.warn("S-124 exchange set files not found on disk for warning {} ({})", warning.formattedWarningFullNumber(), warning.getId());
        }

        return summary;
    }

    private static String resolveLocalizedTitle(Warning warning, String lang) {
        if (warning.getTitles() == null || warning.getTitles().isEmpty()) {
            return null;
        }
        return warning.getTitles().stream()
            .filter(t -> StringUtils.equalsIgnoreCase(lang, t.getLanguage()) && StringUtils.isNotBlank(t.getText()))
            .map(LocalizedText::getText)
            .findFirst()
            .or(() -> warning.getTitles().stream()
                .filter(t -> StringUtils.equalsIgnoreCase(S124v2Util.DEFAULT_LANGUAGE, t.getLanguage()) && StringUtils.isNotBlank(t.getText()))
                .map(LocalizedText::getText)
                .findFirst())
            .map(String::trim)
            .orElse(null);
    }

    private static Instant resolveLastModifiedInstant(Warning warning) {
        if (warning.getLastUpdate() != null) {
            return warning.getLastUpdate();
        }
        if (warning.getPublicationTime() != null) {
            return warning.getPublicationTime();
        }
        return warning.getCreationDate();
    }

    private static boolean hasExchangeSetLoadError(DataResponseObject obj) {
        if (obj == null || startsWithErrorBytes(obj.getData())) {
            return true;
        }
        final String sig = Optional.ofNullable(obj.getExchangeMetadata())
            .map(SECOM_ExchangeMetadataObject::getDigitalSignatureValue)
            .map(DigitalSignatureValue::getDigitalSignature)
            .orElse(null);
        return StringUtils.isBlank(sig) || sig.startsWith("ERROR");
    }

    private static boolean startsWithErrorBytes(byte[] data) {
        return data == null
            || (data.length >= 5 && data[0] == 'E' && data[1] == 'R' && data[2] == 'R' && data[3] == 'O' && data[4] == 'R');
    }

    private static String extractExchangeSetErrorText(DataResponseObject obj) {
        if (obj == null) {
            return "ERROR";
        }
        if (startsWithErrorBytes(obj.getData())) {
            return obj.getData() == null ? "ERROR" : new String(obj.getData(), StandardCharsets.UTF_8);
        }
        return Optional.ofNullable(obj.getExchangeMetadata())
            .map(SECOM_ExchangeMetadataObject::getDigitalSignatureValue)
            .map(DigitalSignatureValue::getDigitalSignature)
            .orElse("ERROR");
    }

    private List<DataResponseObject> getDataObjects(List<Warning> warnings, String serviceInstanceId) {
        final List<DataResponseObject> objectsReturned = new ArrayList<>();
        final String lang = getLang(serviceInstanceId);
        warnings.forEach(warning -> {

            final String errorMsg = "ERROR for " + warning.formattedWarningFullNumber() + " with id " + warning.getId();

            // Create a digital signature value
            final DigitalSignatureValue digitalSignatureValue = new DigitalSignatureValue();
            digitalSignatureValue.setPublicRootCertificateThumbprint(getRootCertificateThumbprint(getSecomCaAlias()));     // secom_root SHA-1 thumbprint
            digitalSignatureValue.setPublicCertificate(getPingSecomCertificateContent());                                  // ping_secom full X.509 certificate (Base64)
            try {
                digitalSignatureValue.setDigitalSignature(getEchangeSetSignHexData(warning, lang));                        // ping_secom signature Hex over .ZIP
            } catch (SecomException e) {
                digitalSignatureValue.setDigitalSignature(errorMsg);
                log.error("Failed to get digital signature for warning {} with id {}", warning.formattedWarningFullNumber(), warning.getId(), e);
            }

            // Create SECOM exchange metadata
            final SECOM_ExchangeMetadataObject exchangeMetadata = new SECOM_ExchangeMetadataObject();
            exchangeMetadata.setDataProtection(Boolean.FALSE);
            exchangeMetadata.setProtectionScheme(PROTECTION_SCHEME);
            exchangeMetadata.setDigitalSignatureReference(resolveSecomDigitalSignatureAlgorithm());
            exchangeMetadata.setDigitalSignatureValue(digitalSignatureValue);
            exchangeMetadata.setCompressionFlag(resolveSecomCompressionFlag());

            // Create a digital signature value
            final DataResponseObject dataResponseObject = new DataResponseObject();
            try {
                dataResponseObject.setData(getEchangeSetBase64Data(warning, lang).getBytes(StandardCharsets.UTF_8));
            } catch (SecomException e) {
                dataResponseObject.setData(errorMsg.getBytes(StandardCharsets.UTF_8));
                log.error("Failed to get EchangeSet Base64 Data for warning {} with id {}", warning.formattedWarningFullNumber(), warning.getId(), e);
            }
            dataResponseObject.setExchangeMetadata(exchangeMetadata);
            dataResponseObject.setAckRequest(AckRequestEnum.NO_ACK_REQUESTED);
            objectsReturned.add(dataResponseObject);
        });
        return objectsReturned;
    }

    private String getEchangeSetBase64Data(Warning warning, String lang) {
        final File base64zip = getEchangeSetBase64ZipFullpath(warning, lang);
        return readFile(base64zip);
    }

    private String getEchangeSetSignHexData(Warning warning, String lang) {
        final File base64zip = getEchangeSetSignHexFullpath(warning, lang);
        return readFile(base64zip);
    }

    private String readFile(File file) {
        try {
            return Files.readString(file.toPath());
        } catch (IOException e) {
            throw new SecomException("Failed to read file " + file, e);
        }
    }

    private File getEchangeSetBase64ZipFullpath(Warning warning, String lang) {
        return Path.of(getExchangeSetFullpath(warning, lang) + ZIP_BASE_64_EXT).toFile();
    }

    private File getEchangeSetSignHexFullpath(Warning warning, String lang) {
        return Path.of(getExchangeSetFullpath(warning, lang) + SIGN_HEX_EXT).toFile();
    }

    private Path getExchangeSetFullpath(Warning warning, String lang) {
        return s124ExchangeSetLocator.getExchangeSetFullpath(warning, lang);
    }

    private String getIhoProducerFolderName(Warning warning) {
        return s124ExchangeSetLocator.getIhoProducerFolderName(warning);
    }

    /**
     * PISAC: paquete S-124 firmado (.ZIP) en inglés de un aviso publicado, para la descarga desde el portal.
     * Es el mismo archivo que se genera al publicar y que entrega SECOM.
     *
     * @throws NotFoundException si el aviso no existe, no está publicado, no produce S-124, su serie no tiene el inglés como
     *                           idioma obligatorio o el paquete no se generó
     */
    public Path getPublishedExchangeSetZip(UUID warningId) throws NotFoundException {
        final Warning warning = warningService.getWarningById(warningId);
        if (!S124DownloadUtil.isDownloadAvailable(warning)) {
            throw new NotFoundException("s124-exchange-set-not-available");
        }
        final Path zip = s124ExchangeSetLocator.getDownloadZip(warning);
        if (!Files.isRegularFile(zip)) {
            log.warn("S-124 exchange set not found for warning {} ({}): {}", warning.formattedWarningFullNumber(), warningId, zip);
            throw new NotFoundException("s124-exchange-set-not-available");
        }
        return zip;
    }

    private List<Warning> getWarnings(String serviceInstanceId, UUID dataReference, int page, int size)
        throws NotFoundException, BadRequestException, ForbiddenException {
        final List<Warning> warnings = new ArrayList<>();
        // get all warnings from serie and lang if no dataReference, else get only one warning of serie/lang with this dataReference id
        if (dataReference != null) {
            warnings.add(getWarning(serviceInstanceId, dataReference));
        } else {
            warnings.addAll(getPublishedWarningsInSerie(getSerieFromServiceInstanceId(serviceInstanceId), page, size));
        }
        return warnings;
    }

    public Warning getWarning(String serviceInstanceId, UUID dataReference) throws NotFoundException, BadRequestException, ForbiddenException {
        // look for warning existence, if published, if in the serie with the lang provided
        final Warning found;

        try {
            found = warningService.getWarningById(dataReference);
        } catch (NotFoundException e) {
            throw new NotFoundException("Warning with id " + dataReference + " not found");
        }

        final Serie serieFound = getSerieFromServiceInstanceId(serviceInstanceId);

        if (!Objects.equals(found.getSerie().getId(), serieFound.getId())) {
            throw new BadRequestException("serie " + serieFound.getName() + " found from serviceInstanceId " + serviceInstanceId + " does not match warning " +
                "serie " + found.getSerie().getName());
        }

        if (found.getStatus() != PUBLISHED) {
            throw new NotFoundException("Status of warning with id " + dataReference + " is not published");
        }


        return found;
    }

    private static String getLang(String serviceInstanceId) {
        return serviceInstanceId.substring(serviceInstanceId.lastIndexOf("_") + 1);
    }

    public Serie getSerieFromServiceInstanceId(String serviceInstanceId) throws NotFoundException, BadRequestException, ForbiddenException {
        // PISAC: el original solo aceptaba _fr o _en, así que la instancia en español (_es) respondía 400 aunque su paquete
        // existiera. Se acepta cualquier sufijo de idioma; más abajo se valida que sea un idioma obligatorio de la serie.
        if (serviceInstanceId.lastIndexOf("_") <= 0 || serviceInstanceId.endsWith("_")) {
            throw new BadRequestException("serviceInstanceId must end with _<language>, e.g. _en or _es");
        }

        final String serieNamePart = serviceInstanceId.substring(0, serviceInstanceId.lastIndexOf("_"));
        final String languagePart = getLang(serviceInstanceId);
        final String serieNameFound = serieNamePart.replace("_", " ");

        final Optional<Serie> expectedFromServiceInstanceId = serieRepository.findOneByNameIgnoreCase(serieNameFound);
        if (expectedFromServiceInstanceId.isEmpty()) {
            throw new NotFoundException(serieNameFound + " is unknown");
        }

        final Serie serieFound = expectedFromServiceInstanceId.get();
        if (!serieFound.getMandatoryLanguages().contains(languagePart)) {
            throw new BadRequestException("language " + languagePart + " is not mandatory for serie " + serieFound.getName());
        }

        if (StringUtils.isBlank(serieFound.getS124Identifier())) {
            throw new ForbiddenException("Serie " + serieFound.getName() + " has no S124 identifier and is not allowed to produce S124 data.");
        }

        return serieFound;
    }

    private List<Warning> getPublishedWarningsInSerie(Serie serie, int page, int size) {
        return warningService.getPublishedWarnings(serie, page, size).getContent();
    }

    private String getRootCertificateThumbprint(String caAlias) {
        try {
            return DigitalSignatureUtils.getThumbprint(getCertificate(caAlias));
        } catch (CertificateException | KeyStoreException | IOException | NoSuchAlgorithmException e) {
            throw new SecomException("Failed to get root certificate thumbprint with alias " + caAlias, e);
        }
    }

    private String getPingSecomCertificateContent() {
        try {
            return getCertificateContent(getSecomAlias());
        } catch (ServiceException e) {
            throw new SecomException("Failed to get X.509 certificate content with alias " + getSecomAlias(), e);
        }
    }
}
