package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.GetSummaryResponseObjectDto;
import fr.shom.ping.model.dto.PingResponseObjectDto;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.model.predicate.SecomSummarySearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.SecomWarningSpatialRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.utils.S100Util;
import fr.shom.ping.utils.S124v2Util;
import jakarta.xml.bind.DatatypeConverter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.grad.secom.core.models.CapabilityResponseObject;
import org.grad.secom.core.models.DataResponseObject;
import org.grad.secom.core.models.DigitalSignatureValue;
import org.grad.secom.core.models.SECOM_ExchangeMetadataObject;
import org.grad.secom.core.models.SummaryObject;
import org.grad.secom.core.models.enums.ContainerTypeEnum;
import org.grad.secom.core.models.enums.DigitalSignatureAlgorithmEnum;
import org.grad.secom.core.models.enums.SECOM_DataProductType;
import org.grad.secom.core.utils.PkiUtils;
import org.grad.secom.core.utils.SecomPemUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.mockito.Mockito;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

class SecomAndS100ComplianceTest {

    private static final String TEST_KS_PASSWORD = "test-secom-ohi-password";
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 3857);

    @TempDir
    Path tempDir;

    private Path keystorePath;
    private Path s124Folder;
    private PingProperties pingProperties;
    private SerieRepository serieRepository;
    private WarningService warningService;
    private WarningRepository warningRepository;
    private SecomWarningSpatialRepository secomWarningSpatialRepository;
    private SecomService secomService;

    @BeforeEach
    void setUp() throws Exception {
        keystorePath = tempDir.resolve("test_secom_keystore.jks");
        s124Folder = tempDir.resolve("s124");
        Files.createDirectories(s124Folder);

        generateEcP384Keystore(keystorePath, TEST_KS_PASSWORD);

        pingProperties = PingProperties.builder()
            .generatedS124Folder(s124Folder.toString())
            .s124sanitizeRegex("[/\\\\:*?\"<>|]")
            .s100RootFolderName("S100_ROOT")
            .s124FolderName("S-124")
            .datasetFilesFolderName("DATASET_FILES")
            .secomPageSizeMax(40)
            .keystore(
                PingProperties.KeyStoreConfiguration.builder()
                    .path(keystorePath.toString())
                    .type("JKS")
                    .password(TEST_KS_PASSWORD)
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
                    .name("Servicio de Hidrografia, Oceanografia, Meteorologia y Cartografiado Nautico (SHN Venezuela)")
                    .address("Playa Grande, La Guaira")
                    .country("Venezuela")
                    .electronicMailAddress("shnayunav@shn.gob.ve")
                    .function("information")
                    .linkage("https://pisac.shn.gob.ve")
                    .resourceName("PISAC")
                    .build()
            )
            .build();

        S124v2Util s124v2Util = newInstance(S124v2Util.class);
        S100Util s100Util = newInstance(S100Util.class);
        S124ExchangeSetLocator locator = new S124ExchangeSetLocator(pingProperties);

        serieRepository = Mockito.mock(SerieRepository.class);
        warningService = Mockito.mock(WarningService.class);
        warningRepository = Mockito.mock(WarningRepository.class);
        secomWarningSpatialRepository = Mockito.mock(SecomWarningSpatialRepository.class);

        secomService = new SecomService(
            pingProperties, s124v2Util, s100Util, serieRepository, warningService, warningRepository, locator,
            secomWarningSpatialRepository
        );
    }

    @Test
    void secomGetResponseObjectCompliesWithIec63173AndSecomLibVerification() throws Exception {
        Warning warning = buildSampleCoastalWarning();
        Serie serie = warning.getSerie();

        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning);

        when(serieRepository.checkIfServiceInstanceIsAvailable("advertencia_costera_ve_en")).thenReturn(true);
        when(serieRepository.findOneByNameIgnoreCase(argThat(s -> "ADVERTENCIA COSTERA VE".equalsIgnoreCase(s))))
            .thenReturn(Optional.of(serie));
        when(secomWarningSpatialRepository.findPublishedWarnings(
            eq(serie.getId()), isNull(), isNull(), isNull(), isNull(), eq(1), eq(10)
        )).thenReturn(new SecomFilteredWarningsPage(List.of(warning), 1));

        GetResponseObjectDto response = secomService.getResponseObject(
            "advertencia_costera_ve_en",
            SecomGetResponseObjectSearchCriteria.builder().page(1).pageSize(10).build()
        );

        assertThat(response.getResponseText()).isNull();
        assertThat(response.getDataResponseObject()).hasSize(1);

        DataResponseObject item = response.getDataResponseObject().get(0);
        SECOM_ExchangeMetadataObject metadata = item.getExchangeMetadata();
        assertThat(metadata.getDataProtection()).isFalse();
        assertThat(metadata.getProtectionScheme()).isEqualTo("SECOM");
        assertThat(metadata.getCompressionFlag()).isFalse();
        assertThat(metadata.getDigitalSignatureReference()).isEqualTo(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA);

        DigitalSignatureValue sigValue = metadata.getDigitalSignatureValue();

        // 1) Un cliente SECOM estándar (SECOMLib) debe poder parsear publicCertificate como X.509 completo
        X509Certificate secomLeafCert = SecomPemUtils.getCertFromPem(sigValue.getPublicCertificate());
        assertThat(secomLeafCert).isNotNull();
        assertThat(secomLeafCert.getSubjectX500Principal().getName()).contains("CN=PISAC SECOM");

        // 2) Huella SHA-1 minúsculas y validación de cadena PKIX con el mismo método que ejecuta SecomSignatureFilter
        X509Certificate secomRootCert = loadCertificateFromTestKeystore("secom_root");
        String expectedThumbprint = SecomPemUtils.getCertThumbprint(secomRootCert, "SHA-1");
        assertThat(sigValue.getPublicRootCertificateThumbprint()).isEqualTo(expectedThumbprint);

        KeyStore clientTrustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        clientTrustStore.load(null, null);
        clientTrustStore.setCertificateEntry("secom_root", secomRootCert);
        secomLeafCert.checkValidity();
        secomLeafCert.verify(secomRootCert.getPublicKey());
        assertThat(PkiUtils.verifyCertificateChain(secomLeafCert, clientTrustStore)).isTrue();

        // 3) Firma ECDSA P-384 verificada directamente sobre los bytes crudos del .ZIP (sin doble hash)
        byte[] rawZipBytes = Base64.getDecoder().decode(new String(item.getData(), StandardCharsets.UTF_8));
        byte[] secomSignatureBytes = DatatypeConverter.parseHexBinary(sigValue.getDigitalSignature());

        Signature verifier = Signature.getInstance(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA.getValue());
        verifier.initVerify(secomLeafCert.getPublicKey());
        verifier.update(rawZipBytes);
        assertThat(verifier.verify(secomSignatureBytes)).isTrue();
    }

    @Test
    void s100Part15ExchangeSetSignaturesAndCatalogXmlComplyWithStandard() throws Exception {
        Warning warning = buildSampleCoastalWarning();
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning);

        Path zipPath = s124Folder
            .resolve("VE00")
            .resolve("2026")
            .resolve("124VE00C000526E")
            .resolve("124VE00C000526E.ZIP");
        assertThat(zipPath).isRegularFile();

        Map<String, byte[]> entries = unzipEntries(Files.readAllBytes(zipPath));
        assertThat(entries.keySet()).containsExactlyInAnyOrder(
            "S100_ROOT/CATALOG.XML",
            "S100_ROOT/CATALOG.SIGN",
            "S100_ROOT/S-124/DATASET_FILES/124VE00C000526E.gml"
        );

        byte[] catalogXmlBytes = entries.get("S100_ROOT/CATALOG.XML");
        byte[] catalogSignBytes = entries.get("S100_ROOT/CATALOG.SIGN");
        byte[] datasetGmlBytes = entries.get("S100_ROOT/S-124/DATASET_FILES/124VE00C000526E.gml");

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);

        // 1) Validar CATALOG.SIGN (StandaloneDigitalSignature XML conforme a S-100 Parte 15)
        Document catalogSignDoc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(catalogSignBytes));
        Element signRoot = catalogSignDoc.getDocumentElement();
        assertThat(signRoot.getNamespaceURI()).isEqualTo("http://www.iho.int/s100/se/5.0");
        assertThat(signRoot.getLocalName()).isEqualTo("StandaloneDigitalSignature");

        String signedFilename = signRoot.getElementsByTagNameNS("http://www.iho.int/s100/se/5.0", "filename")
            .item(0).getTextContent().trim();
        assertThat(signedFilename).isEqualTo("CATALOG.XML");

        Element catalogSigEl = (Element) signRoot.getElementsByTagNameNS("http://www.iho.int/s100/se/5.0", "digitalSignature").item(0);
        assertThat(catalogSigEl.getAttribute("certificateRef")).isEqualTo("shn");
        byte[] catalogSigDer = Base64.getDecoder().decode(catalogSigEl.getTextContent().trim());
        // ASN.1 DER SEQUENCE comienza con 0x30 (no con '3' ASCII hexadecimal)
        assertThat(catalogSigDer[0]).isEqualTo((byte) 0x30);

        Map<String, X509Certificate> catalogCerts = extractCertificates(signRoot);
        X509Certificate shnCert = catalogCerts.get("shn");
        X509Certificate s100RootCert = catalogCerts.get("s100_root");
        assertThat(shnCert).isNotNull();
        assertThat(shnCert.getSubjectX500Principal().getName()).contains("CN=urn:mrn:iho:VE00:00570", "ST=DATA_PRODUCER");
        shnCert.verify(s100RootCert.getPublicKey());

        Signature catalogVerifier = Signature.getInstance("SHA384withECDSA");
        catalogVerifier.initVerify(shnCert.getPublicKey());
        catalogVerifier.update(catalogXmlBytes);
        assertThat(catalogVerifier.verify(catalogSigDer)).isTrue();

        // 2) Validar CATALOG.XML y firma directa sobre el .gml (S-100 Parte 17 + Parte 15)
        Document catalogDoc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(catalogXmlBytes));
        Element xcRoot = catalogDoc.getDocumentElement();
        assertThat(xcRoot.getNamespaceURI()).isEqualTo("http://www.iho.int/s100/xc/5.0");
        assertThat(xcRoot.getLocalName()).isEqualTo("S100_ExchangeCatalogue");

        String productVersion = xcRoot.getElementsByTagNameNS("http://www.iho.int/s100/xc/5.0", "version")
            .item(0).getTextContent().trim();
        assertThat(productVersion).isEqualTo("2.0.0");

        Element datasetSigEl = (Element) xcRoot.getElementsByTagNameNS("http://www.iho.int/s100/se/5.0", "S100_SE_DigitalSignature").item(0);
        assertThat(datasetSigEl.getAttribute("certificateRef")).isEqualTo("shn");
        byte[] datasetSigDer = Base64.getDecoder().decode(datasetSigEl.getTextContent().trim());
        assertThat(datasetSigDer[0]).isEqualTo((byte) 0x30);

        Signature datasetVerifier = Signature.getInstance("SHA384withECDSA");
        datasetVerifier.initVerify(shnCert.getPublicKey());
        datasetVerifier.update(datasetGmlBytes);
        assertThat(datasetVerifier.verify(datasetSigDer)).isTrue();

        // 3) Comprobar que cualquier alteración de 1 byte en el .gml invalida la firma
        byte[] tamperedGml = datasetGmlBytes.clone();
        tamperedGml[tamperedGml.length - 5] ^= 0x01;
        datasetVerifier.initVerify(shnCert.getPublicKey());
        datasetVerifier.update(tamperedGml);
        assertThat(datasetVerifier.verify(datasetSigDer)).isFalse();
    }

    @Test
    void dataReferenceLookupComparesSerieUuidByValueAndFiltersMissingSignatureFiles() throws Exception {
        Warning warning = buildSampleCoastalWarning();
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning);

        // Instancia Serie distinta con una copia nueva de UUID (misma cadena, distinta referencia de objeto)
        UUID sameSerieUuidDifferentInstance = UUID.fromString(warning.getSerie().getId().toString());
        Serie detachedSerie = Serie.builder()
            .id(sameSerieUuidDifferentInstance)
            .name(warning.getSerie().getName())
            .internationalName(warning.getSerie().getInternationalName())
            .type(warning.getSerie().getType())
            .s124Identifier(warning.getSerie().getS124Identifier())
            .maritimeService(warning.getSerie().getMaritimeService())
            .mandatoryLanguages(warning.getSerie().getMandatoryLanguages())
            .optionalLanguages(warning.getSerie().getOptionalLanguages())
            .build();

        when(serieRepository.checkIfServiceInstanceIsAvailable("advertencia_costera_ve_en")).thenReturn(true);
        when(serieRepository.findOneByNameIgnoreCase(argThat(s -> "ADVERTENCIA COSTERA VE".equalsIgnoreCase(s))))
            .thenReturn(Optional.of(detachedSerie));
        when(warningService.getWarningById(warning.getId())).thenReturn(warning);

        // 1) Con todos los archivos presentes, la consulta por dataReference debe funcionar con UUIDs distintos en memoria
        GetResponseObjectDto okResponse = secomService.getResponseObject(
            "advertencia_costera_ve_en",
            SecomGetResponseObjectSearchCriteria.builder().dataReference(warning.getId()).page(1).pageSize(1).build()
        );
        assertThat(okResponse.getDataResponseObject()).hasSize(1);
        assertThat(okResponse.getPagination().getTotalItems()).isEqualTo(1);

        // 2) Si falta el archivo .SIGN.hex pero existe .ZIP.base64, debe filtrarse sin enviar "ERROR..." como firma al ECDIS
        Path signHexPath = s124Folder.resolve("VE00").resolve("2026")
            .resolve("124VE00C000526E").resolve("124VE00C000526E.SIGN.hex");
        Files.delete(signHexPath);

        GetResponseObjectDto errorFilteredResponse = secomService.getResponseObject(
            "advertencia_costera_ve_en",
            SecomGetResponseObjectSearchCriteria.builder().dataReference(warning.getId()).page(1).pageSize(1).build()
        );
        assertThat(errorFilteredResponse.getDataResponseObject()).isEmpty();
        assertThat(errorFilteredResponse.getPagination().getTotalItems()).isZero();
        assertThat(errorFilteredResponse.getResponseText()).contains("ERROR");
    }

    @Test
    void pingCapabilityAndSummaryComplyWithIec63173AndFilterContracts() throws Exception {
        Warning warning = buildSampleCoastalWarning();
        Serie serie = warning.getSerie();
        secomService.generatePublishedExchangeSetFile(s124Folder.toString(), warning);

        when(serieRepository.checkIfServiceInstanceIsAvailable("advertencia_costera_ve_en")).thenReturn(true);
        when(serieRepository.checkIfServiceInstanceIsAvailable("advertencia_costera_ve_es")).thenReturn(true);
        when(serieRepository.checkIfServiceInstanceIsAvailable("inexistente_es")).thenReturn(false);
        when(serieRepository.findOneByNameIgnoreCase(argThat(s -> "ADVERTENCIA COSTERA VE".equalsIgnoreCase(s))))
            .thenReturn(Optional.of(serie));

        // 1) /v1/ping
        PingResponseObjectDto pingOk = secomService.ping("advertencia_costera_ve_en");
        assertThat(pingOk).isNotNull();
        assertThatThrownBy(() -> secomService.ping("inexistente_es")).isInstanceOf(NotFoundException.class);

        // 2) /v1/capability -> getSummary: true
        CapabilityResponseObject capability = secomService.getCapability("advertencia_costera_ve_en");
        assertThat(capability.getCapability()).hasSize(1);
        assertThat(capability.getCapability().get(0).getImplementedInterfaces().getGet()).isTrue();
        assertThat(capability.getCapability().get(0).getImplementedInterfaces().getGetSummary()).isTrue();

        // 3) /v1/object/summary en EN y ES con filtro espacial WKT y temporal UTC
        Path zipEn = s124Folder.resolve("VE00").resolve("2026").resolve("124VE00C000526E").resolve("124VE00C000526E.ZIP");
        long expectedZipEnSize = Files.size(zipEn);

        when(secomWarningSpatialRepository.findPublishedWarnings(
            eq(serie.getId()), isNull(), any(String.class), any(Instant.class), any(Instant.class), eq(1), eq(10)
        )).thenReturn(new SecomFilteredWarningsPage(List.of(warning), 1));

        GetSummaryResponseObjectDto summaryEn = secomService.getSummary(
            "advertencia_costera_ve_en",
            SecomSummarySearchCriteria.builder()
                .containerType(1)
                .dataProductType(SECOM_DataProductType.S124)
                .productVersion("2.0.0")
                .geometry("POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))")
                .validFrom("2026-12-01T00:00:00Z")
                .validTo("2026-12-31T23:59:59Z")
                .page(1)
                .pageSize(10)
                .build()
        );

        assertThat(summaryEn.getResponseText()).isNull();
        assertThat(summaryEn.getPagination().getTotalItems()).isEqualTo(1);
        assertThat(summaryEn.getPagination().getMaxItemsPerPage()).isEqualTo(40);
        assertThat(summaryEn.getSummaryObject()).hasSize(1);

        SummaryObject itemEn = summaryEn.getSummaryObject().get(0);
        assertThat(itemEn.getDataReference()).isEqualTo(warning.getId());
        assertThat(itemEn.getContainerType()).isEqualTo(ContainerTypeEnum.S100_ExchangeSet);
        assertThat(itemEn.getDataProductType()).isEqualTo(SECOM_DataProductType.S124);
        assertThat(itemEn.getInfo_identifier()).isEqualTo("124VE00C000526E");
        assertThat(itemEn.getInfo_name()).isEqualTo("COASTAL WARNING VE 5/26");
        assertThat(itemEn.getInfo_status()).isEqualTo("present");
        assertThat(itemEn.getInfo_productVersion()).isEqualTo("2.0.0");
        assertThat(itemEn.getInfo_size()).isEqualTo(expectedZipEnSize);
        assertThat(itemEn.getInfo_lastModifiedDate()).isNotNull();

        GetSummaryResponseObjectDto summaryEs = secomService.getSummary(
            "advertencia_costera_ve_es",
            SecomSummarySearchCriteria.builder()
                .geometry("POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))")
                .validFrom("20261201T000000Z")
                .validTo("20261231T235959Z")
                .page(1)
                .pageSize(10)
                .build()
        );
        assertThat(summaryEs.getSummaryObject().get(0).getInfo_identifier()).isEqualTo("124VE00C000526S");
        assertThat(summaryEs.getSummaryObject().get(0).getInfo_name()).isEqualTo("ADVERTENCIA COSTERA VE 5/26");

        // 4) dataReference + filtro espacial fuera del area devuelve 200 equivalente (lista vacia, totalItems = 0)
        when(warningService.getWarningById(warning.getId())).thenReturn(warning);
        when(secomWarningSpatialRepository.findPublishedWarnings(
            eq(serie.getId()), eq(warning.getId()), any(String.class), isNull(), isNull(), eq(1), eq(1)
        )).thenReturn(new SecomFilteredWarningsPage(List.of(), 0));

        GetResponseObjectDto filteredOut = secomService.getResponseObject(
            "advertencia_costera_ve_en",
            SecomGetResponseObjectSearchCriteria.builder()
                .dataReference(warning.getId())
                .geometry("POLYGON((-30 30, -29 30, -29 31, -30 31, -30 30))")
                .page(1)
                .pageSize(1)
                .build()
        );
        assertThat(filteredOut.getDataResponseObject()).isEmpty();
        assertThat(filteredOut.getPagination().getTotalItems()).isZero();

        // 5) unlocode no vacio y WKT corrupto lanzan BadRequestException
        assertThatThrownBy(() -> secomService.getSummary(
            "advertencia_costera_ve_en",
            SecomSummarySearchCriteria.builder().unlocode("VELAG").build()
        )).isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> secomService.getSummary(
            "advertencia_costera_ve_en",
            SecomSummarySearchCriteria.builder().geometry("POLYGON((INVALID))").build()
        )).isInstanceOf(BadRequestException.class);
    }

    private X509Certificate loadCertificateFromTestKeystore(String alias) throws Exception {
        KeyStore ks = KeyStore.getInstance("JKS");
        try (InputStream in = Files.newInputStream(keystorePath)) {
            ks.load(in, TEST_KS_PASSWORD.toCharArray());
        }
        return (X509Certificate) ks.getCertificate(alias);
    }

    private static Map<String, X509Certificate> extractCertificates(Element parent) throws Exception {
        Map<String, X509Certificate> map = new HashMap<>();
        NodeList nodes = parent.getElementsByTagNameNS("http://www.iho.int/s100/se/5.0", "certificate");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element certEl = (Element) nodes.item(i);
            String id = certEl.getAttribute("id");
            X509Certificate cert = SecomPemUtils.getCertFromPem(certEl.getTextContent().trim());
            map.put(id, cert);
        }
        return map;
    }

    private static Map<String, byte[]> unzipEntries(byte[] zipBytes) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName().replace('\\', '/'), zis.readAllBytes());
                }
            }
        }
        return entries;
    }

    private static <T> T newInstance(Class<T> clazz) throws Exception {
        Constructor<T> ctor = clazz.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void generateEcP384Keystore(Path ksFile, String password) throws Exception {
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        String keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool").toString();
        Path work = ksFile.getParent().resolve("ks_tmp");
        Files.createDirectories(work);

        createSignedEcPair(keytool, ksFile, work, password,
            "s100_root", "CN=SHN S-100 Root CA (Test), O=SHN Venezuela, C=VE",
            "shn", "CN=urn:mrn:iho:VE00:00570, O=SHN Venezuela, ST=DATA_PRODUCER, C=VE");

        createSignedEcPair(keytool, ksFile, work, password,
            "secom_root", "CN=SHN SECOM Root CA (Test), O=SHN Venezuela, C=VE",
            "ping_secom", "CN=PISAC SECOM (Test), O=SHN Venezuela, C=VE");
    }

    private static void createSignedEcPair(String keytool, Path ksFile, Path work, String password,
        String rootAlias, String rootDname, String leafAlias, String leafDname) throws Exception {

        runKeytool(List.of(
            keytool, "-genkeypair", "-alias", rootAlias, "-dname", rootDname,
            "-keyalg", "EC", "-groupname", "secp384r1", "-sigalg", "SHA384withECDSA", "-validity", "365",
            "-ext", "bc:c=ca:true,pathlen:0", "-ext", "ku:c=keyCertSign,cRLSign",
            "-keystore", ksFile.toString(), "-storetype", "JKS", "-storepass", password, "-keypass", password, "-noprompt"
        ));
        runKeytool(List.of(
            keytool, "-genkeypair", "-alias", leafAlias, "-dname", leafDname,
            "-keyalg", "EC", "-groupname", "secp384r1", "-sigalg", "SHA384withECDSA", "-validity", "365",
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
            "-sigalg", "SHA384withECDSA", "-validity", "365",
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

    private static Warning buildSampleCoastalWarning() {
        MaritimeService service = MaritimeService.builder()
            .name("SHN")
            .ihoProducerCode("VE00")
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
        info.add(LocalizedText.builder().language("es").text("Faro apagado en La Guaira. Navegar con precaucion.").build());
        info.add(LocalizedText.builder().language("en").text("Lighthouse unlit at La Guaira. Navigate with caution.").build());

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
            .warningNumber(5)
            .year(2026)
            .publicationTime(Instant.parse("2026-12-02T12:00:00Z"))
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .featureParts(parts)
            .build();
    }
}
