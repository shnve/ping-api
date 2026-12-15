package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.ForbiddenException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.exception.S124Exception;
import fr.shom.ping.exception.SecomException;
import fr.shom.ping.exception.ServiceException;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.GetSummaryResponseObjectDto;
import fr.shom.ping.model.dto.PingResponseObjectDto;
import fr.shom.ping.model.dto.SummaryObjectDto;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.model.predicate.SecomSummarySearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.SecomWarningSpatialRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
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
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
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
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import static fr.shom.ping.model.enums.WarningStatus.PUBLISHED;
import static fr.shom.ping.utils.S124Util.INTERNATIONAL_LANGUAGE;
import static java.util.Collections.singletonList;
import static java.util.Optional.ofNullable;
import static org.springframework.util.StringUtils.cleanPath;

@Slf4j
@RequiredArgsConstructor
@Service
public class SecomService {

    public static final String SECOM_SIGNING_ALGORITHM = "SHA384withECDSA";

    public static final String S100_SIGNING_ALGORITHM = "SHA384withECDSA";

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
    private static final Pattern UNLOCODE_PATTERN = Pattern.compile("^[A-Z]{5}$");

    private final PingProperties pingProperties;

    private final S124v2Util s124v2Util;

    private final S100Util s100Util;

    private final SerieRepository serieRepository;

    private final WarningService warningService;

    private final WarningRepository warningRepository;

    private final S124ExchangeSetLocator s124ExchangeSetLocator;

    private final SecomWarningSpatialRepository secomWarningSpatialRepository;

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
        final KeyStore keyStore = KeyStore.getInstance(StringUtils.defaultIfBlank(trustStoreConfiguration.getType(), KEY_STORE_TYPE));
        final char[] password = trustStoreConfiguration.getPassword().toCharArray();
        try (InputStream in = openKeystore(trustStoreConfiguration.getPath())) {
            keyStore.load(in, password);
        }
        return keyStore;
    }

    /**
     * PISAC: aviso al arrancar si se firman los datos S-124 con los certificados de prueba incluidos en el .jar
     * (públicos en el repositorio). En producción {@code KEYSTORE_PATH} debe apuntar al almacén real del servidor.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warnIfEmbeddedTestKeystore() {
        final String path = pingProperties.getKeystore() == null ? null : pingProperties.getKeystore().getPath();
        if (StringUtils.isNotBlank(path) && !path.trim().startsWith(FILE_PREFIX) && !Path.of(path.trim()).isAbsolute()) {
            log.warn("SECOM/S-124: se usan los certificados de PRUEBA incluidos en la aplicacion ({}). "
                + "En produccion defina KEYSTORE_PATH con el almacen real, fuera del repositorio.", path);
        }
    }

    /**
     * PISAC: abre el almacén de certificados.
     * <ul>
     *   <li>Ruta absoluta o con prefijo {@code file:}: archivo del servidor, fuera del repositorio (certificados reales).</li>
     *   <li>Ruta relativa: recurso del classpath, dentro del .jar (certificados autofirmados de prueba; comportamiento original).</li>
     * </ul>
     */
    static InputStream openKeystore(String configuredPath) throws IOException {
        if (StringUtils.isBlank(configuredPath)) {
            throw new IOException("ping.keystore.path no está definido");
        }
        final String path = StringUtils.removeStart(configuredPath.trim(), FILE_PREFIX);
        final Path filePath = Path.of(path);
        if (configuredPath.trim().startsWith(FILE_PREFIX) || filePath.isAbsolute()) {
            final Path normalized = filePath.toAbsolutePath().normalize();
            if (!Files.isRegularFile(normalized) || !Files.isReadable(normalized)) {
                throw new IOException("No se puede leer el almacén de certificados: " + normalized);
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
            final char[] password = pingProperties.getKeystore().getPassword().toCharArray();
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
        try {
            fileBytes = Files.readAllBytes(sourceFile.toPath());
        } catch (IOException e) {
            throw new SecomException("Failed to read file to sign: " + sourceFile, e);
        }

        final byte[] signatureBytes = DigitalSignatureUtils.sign(fileBytes, signingAlgorithm, privateKey);
        final boolean signatureOk = DigitalSignatureUtils.verify(fileBytes, signingAlgorithm, publicKey, signatureBytes);
        if (!signatureOk) {
            throw new SecomException("Signature verification failed for " + sourceFile);
        }
        return signatureBytes;
    }

    public void clean(Path directory) {
        try {
            deleteWorkingDirectory(directory);
        } catch (IOException e) {
            log.warn("Failed to delete working directory: {}", directory, e);
        }
    }

    public static void encodeBase64(File sourceFile, File targetFile) throws IOException {
        byte[] encodedFileBytes = Base64.getEncoder().encode(Files.readAllBytes(sourceFile.toPath()));
        FileUtils.writeByteArrayToFile(targetFile, encodedFileBytes);
    }

    private static void createS100DirectoriesIfNotExists(Path... s100DirPath) throws ServiceException {
        for (Path path : s100DirPath) {
            fr.shom.ping.utils.FileUtils.mkDirIfNotExists(path);
        }
    }

    private Path prepareRequiredS100Folders(Path s124RootDirPath, String issuingAgencyName, Integer warningNumberYear, String exchangeSetIdentifier)
        throws ServiceException {
        // s124/
        //    FR01OHI/      <---- IHO producer code
        //       2024/      <---- warning year number
        //          124FR01OHIS12412323E/  <---- zip directory root containing all zip exchange set files, one per exchange set per lang, CCCC = OHI Producer
        //          Code
        // All following folders are created if not exists but temporarily. Will be removed after the zip file is created
        //             S100_ROOT/
        //                CATALOG.XML       <---- catalog for EN lang
        //                CATALOG.SIGN      <---- signed with SHA384withECDSA
        //                S-124/
        //                   DATASET_FILES/
        //                      124FR01OHIS12412323E.gml
        //                      124FR01OHIS12412323E.sha384
        //                      124FR01OHIS12412323E.SIGN <---- signed with SHA384withECDSA
        //                      124FR01OHIS12412323E.SIGN.hex
        //          124FR01OHIS12412323F/
        //             S100_ROOT/
        //                CATALOG.XML       <---- catalog for FR lang
        //                CATALOG.SIGN
        //                S-124/
        //                   DATASET_FILES/
        //                      124FR01OHIS12412323F.gml
        //                      124FR01OHIS12412323F.sha384
        //                      124FR01OHIS12412323F.SIGN <---- signed with SHA384withECDSA
        //                      124FR01OHIS12412323F.SIGN.hex

        // (0) list required folders containing zip files
        final Path ihoProducerCodeDirPath =
            Path.of(cleanPath(Path.of(s124RootDirPath.toString(), issuingAgencyName).toString()));

        final Path warningNumberYearDirPath =
            Path.of(cleanPath(Path.of(ihoProducerCodeDirPath.toString(), warningNumberYear.toString()).toString()));

        final Path exchangeSetRootDirPath = Path.of(warningNumberYearDirPath.toString(), exchangeSetIdentifier);

        // (1) list required folders containing temporary folders/files
        final Path s100RootDirPath =
            Path.of(cleanPath(Path.of(exchangeSetRootDirPath.toString(), pingProperties.getS100RootFolderName()).toString()));

        final Path s124ExchangeSetDirPath =
            Path.of(cleanPath(Path.of(s100RootDirPath.toString(), pingProperties.getS124FolderName()).toString()));

        final Path datasetFilesDirPath =
            Path.of(cleanPath(Path.of(s124ExchangeSetDirPath.toString(), pingProperties.getDatasetFilesFolderName()).toString()));

        // (2) create all required folders if not exists
        createS100DirectoriesIfNotExists(s124RootDirPath, ihoProducerCodeDirPath, warningNumberYearDirPath, exchangeSetRootDirPath, s100RootDirPath,
            s124ExchangeSetDirPath, datasetFilesDirPath);


        return datasetFilesDirPath;
    }

    public void generatePublishedExchangeSetFile(String targetFolder, Warning warning) throws IOException, ServiceException, SecomException {
        // Prepare issuing agency folder : sanitize folder name and remove special characters like /, \, :, *, ?, ", <, >, |, etc.
        final String ihoProducerFolderName = getIhoProducerFolderName(warning);

        warning.getSerie().getMandatoryLanguages().forEach(lang -> {
            final String langIdentifier = StringUtils.equalsIgnoreCase(lang, INTERNATIONAL_LANGUAGE) ? DEFAULT_LANG_IDENTIFIER_EN : DEFAULT_LANG_IDENTIFIER_ES;
            final String datasetIdentifier = buildDatasetIdentifier(warning, ihoProducerFolderName, langIdentifier);
            final Path issuingAgencyDirPath;
            try {
                issuingAgencyDirPath = prepareRequiredS100Folders(Path.of(targetFolder), ihoProducerFolderName, warning.getYear(), datasetIdentifier);
            } catch (ServiceException e) {
                log.error("Failed to prepare required S-100 folders", e);
                throw new S124Exception("Failed to prepare required S-100 folders: " + e.getMessage());
            }

            final Path datasetFile = Path.of(issuingAgencyDirPath.toString(), String.format(DATASET_FILE_NAME_FORMAT, datasetIdentifier));

            // (1) build warning dataset file
            try {
                s124v2Util.generateGmlDatasetFile(datasetFile.toFile(), warning, lang);
            } catch (ServiceException e) {
                log.error("Failed to generate GML dataset file {}", datasetFile, e);
                throw new S124Exception("Failed to generate GML dataset file " + e.getMessage());
            }

            // (2) sign dataset file directly (S-100 Part 15: Base64 of raw ASN.1 DER signature over .gml bytes)
            final String s100SigningAlgorithm = resolveS100SigningAlgorithm();
            final byte[] datasetSignatureBytes = signFileDirectly(datasetFile.toFile(), getShomAlias(), s100SigningAlgorithm);
            final String datasetSignatureBase64 = Base64.getEncoder().encodeToString(datasetSignatureBytes);

            // (3) build catalog exchange set (generate content, including certificate, save it as file)
            final Path ihoProducerCodeDirPath = Path.of(cleanPath(Path.of(targetFolder, ihoProducerFolderName).toString()));
            final Path warningNumberYearDirPath = Path.of(cleanPath(Path.of(ihoProducerCodeDirPath.toString(), warning.getYear().toString()).toString()));
            final Path exchangeSetRootDirPath = Path.of(warningNumberYearDirPath.toString(), datasetIdentifier);
            final Path s100RootDirPath = Path.of(cleanPath(Path.of(exchangeSetRootDirPath.toString(), pingProperties.getS100RootFolderName()).toString()));
            final Path catalogFile = Path.of(s100RootDirPath.toString(), CATALOG_XML_FILENAME);
            final Path catalogSignFile = Path.of(s100RootDirPath.toString(), CATALOG_SIGN_FILENAME);

            final String shomCertificate;
            try {
                shomCertificate = getShomCertificateContent();
            } catch (SecomException | ServiceException e) {
                log.error("Failed to get shom certificate content", e);
                throw new SecomException("Failed to get shom certificate content", e);
            }

            final String caCertificate;
            try {
                caCertificate = getCaCertificateContent(getS100CaAlias());
            } catch (SecomException | ServiceException e) {
                log.error("Failed to get CA certificate content", e);
                throw new SecomException("Failed to get CA certificate content", e);
            }

            final String datasetFileRelativePath =
                "file:/" + s100RootDirPath.relativize(datasetFile).toString().replace('\\', '/');

            try {
                s100Util.generateCatalogExchangeSetFile(catalogFile.toFile(), getShomAlias(), shomCertificate, getS100CaAlias(), caCertificate,
                    LocalDate.now(ZoneOffset.UTC), singletonList(datasetFileRelativePath), datasetSignatureBase64, pingProperties.getShomOrganizationInfo());
            } catch (ServiceException e) {
                log.error("Failed to generate exchange set xml catalog {}", catalogFile, e);
                throw new SecomException("Failed to generate exchange set xml catalog " + catalogFile, e);
            }

            // (4) sign CATALOG.XML directly and write CATALOG.SIGN (StandaloneDigitalSignature XML per S-100 Part 15)
            final byte[] catalogSignatureBytes = signFileDirectly(catalogFile.toFile(), getShomAlias(), s100SigningAlgorithm);
            final String catalogSignatureBase64 = Base64.getEncoder().encodeToString(catalogSignatureBytes);
            try {
                s100Util.generateCatalogStandaloneSignatureFile(catalogSignFile.toFile(), CATALOG_XML_FILENAME,
                    getShomAlias(), shomCertificate, getS100CaAlias(), caCertificate, catalogSignatureBase64);
            } catch (ServiceException e) {
                log.error("Failed to generate CATALOG.SIGN standalone signature {}", catalogSignFile, e);
                throw new SecomException("Failed to generate CATALOG.SIGN standalone signature " + catalogSignFile, e);
            }

            // (5) create ZIP file (for example: of 124VE00C000126E/ and 124VE00C000126S/)
            final Path zipFile = Path.of(exchangeSetRootDirPath.toString(), datasetIdentifier + ZIP_EXT);
            try {
                ZipUtil.zipDirectory(s100RootDirPath.toString(), zipFile.toString(), pingProperties.getS100RootFolderName());
            } catch (ServiceException e) {
                log.error("Failed to zip directory {}", s100RootDirPath, e);
                throw new SecomException("Failed to zip directory " + s100RootDirPath, e);
            }

            // (6) encode zip file to base64
            final File zipHashFile = Path.of(exchangeSetRootDirPath.toString(), datasetIdentifier + ZIP_BASE_64_EXT).toFile();
            try {
                encodeBase64(zipFile.toFile(), zipHashFile);
            } catch (IOException e) {
                log.error("Failed to encode zip file to base64 {}", zipFile, e);
                throw new SecomException("Failed to encode zip file to base64 " + zipFile, e);
            }

            // (7) sign raw .ZIP bytes directly per IEC 63173-2 (SECOM DigitalSignatureBearer) and store Hex signature
            final DigitalSignatureAlgorithmEnum secomAlgorithm = resolveSecomDigitalSignatureAlgorithm();
            final byte[] zipSignatureBytes = signFileDirectly(zipFile.toFile(), getSecomAlias(), secomAlgorithm.getValue());
            final File zipSignatureHexFile = Path.of(exchangeSetRootDirPath.toString(), datasetIdentifier + SIGN_HEX_EXT).toFile();
            try {
                FileUtils.writeStringToFile(zipSignatureHexFile, DatatypeConverter.printHexBinary(zipSignatureBytes), StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.error("Failed to write SECOM hex signature file {}", zipSignatureHexFile, e);
                throw new SecomException("Failed to write SECOM hex signature file " + zipSignatureHexFile, e);
            }

            // (8) delete S100_ROOT/ directory
            clean(s100RootDirPath);
        });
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
