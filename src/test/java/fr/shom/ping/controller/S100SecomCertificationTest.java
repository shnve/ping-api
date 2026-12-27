package fr.shom.ping.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.shom.ping.PingApiTranslationsRegistry;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.FixedDateRange;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.S100SignatureAuditLogRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.service.S100SignatureAuditService;
import fr.shom.ping.service.S124ExchangeSetLocator;
import fr.shom.ping.service.S124WarningHydratorService;
import fr.shom.ping.service.SecomService;
import fr.shom.ping.service.WarningService;
import fr.shom.ping.utils.S100Util;
import fr.shom.ping.utils.S124v2Util;
import jakarta.xml.bind.DatatypeConverter;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.grad.secom.core.models.CapabilityObject;
import org.grad.secom.core.models.CapabilityResponseObject;
import org.grad.secom.core.models.DataResponseObject;
import org.grad.secom.core.models.DigitalSignatureValue;
import org.grad.secom.core.models.GetResponseObject;
import org.grad.secom.core.models.GetSummaryResponseObject;
import org.grad.secom.core.models.PingResponseObject;
import org.grad.secom.core.models.SECOM_ExchangeMetadataObject;
import org.grad.secom.core.models.SummaryObject;
import org.grad.secom.core.models.enums.ContainerTypeEnum;
import org.grad.secom.core.models.enums.DigitalSignatureAlgorithmEnum;
import org.grad.secom.core.models.enums.InfoStatusEnum;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-008 V11-10): suite integradora de certificacion cruzada OHI S-100 Parte 15 y SECOM v1 (IEC 63173-2)
@WebMvcTest(controllers = {SecomController.class, SecomAdminController.class})
@Import({
    PingProperties.class,
    S124v2Util.class,
    S100Util.class,
    S124ExchangeSetLocator.class,
    S100SignatureAuditService.class,
    S124WarningHydratorService.class,
    SecomService.class
})
@TestPropertySource(properties = {
    "ping.secom-page-size-max=40",
    "ping.secom-max-wkt-length=8192",
    "ping.secom-max-wkt-vertices=500",
    "ping.s124-sanitize-regex=[/\\\\:*?\"<>|]",
    "ping.s100-root-folder-name=S100_ROOT",
    "ping.s124-folder-name=S-124",
    "ping.dataset-files-folder-name=DATASET_FILES",
    "ping.keystore.type=JKS",
    "ping.keystore.s100.alias-ca=s100_root",
    "ping.keystore.s100.alias-shom=shn",
    "ping.keystore.s100.signing-algorithm=SHA384withECDSA",
    "ping.keystore.secom.alias-ca=secom_root",
    "ping.keystore.secom.alias-secom=ping_secom",
    "ping.keystore.secom.digital-signature-algorithm=SHA2_384_WITH_ECDSA",
    "ping.keystore.secom.compression-flag=false",
    "ping.shom-organization-info.name=Servicio de Hidrografia, Oceanografia, Meteorologia y Cartografiado Nautico (SHN Venezuela)",
    "ping.shom-organization-info.address=Playa Grande, La Guaira",
    "ping.shom-organization-info.country=Venezuela",
    "ping.shom-organization-info.electronic-mail-address=shnayunav@shn.gob.ve",
    "ping.shom-organization-info.function=information",
    "ping.shom-organization-info.linkage=https://pisac.shn.gob.ve",
    "ping.shom-organization-info.resource-name=PISAC"
})
class S100SecomCertificationTest extends AbstractPingWebMvcTest {

    private static final String S100_SE_NS = "http://www.iho.int/s100/se/5.0";
    private static final String S100_XC_NS = "http://www.iho.int/s100/xc/5.0";
    private static final String TEST_KS_PASSWORD = "cert-ohi-secom-v110-password";
    private static final String INSTANCE_ES = "advertencia_costera_ve_es";
    private static final String INSTANCE_EN = "advertencia_costera_ve_en";
    private static final GeometryFactory GEOMETRY_FACTORY_3857 = new GeometryFactory(new PrecisionModel(), 3857);

    @TempDir
    Path tempDir;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PingProperties pingProperties;

    @Autowired
    private SecomService secomService;

    @MockitoBean
    private PingApiTranslationsRegistry translationsRegistry;

    @MockitoBean
    private SerieRepository serieRepository;

    @MockitoBean
    private WarningService warningService;

    @MockitoBean
    private WarningRepository warningRepository;

    @MockitoBean
    private SecomWarningSpatialRepository secomWarningSpatialRepository;

    @MockitoBean
    private S100SignatureAuditLogRepository auditLogRepository;

    private Path preProdKeystorePath;
    private Path officialOhiKeystorePath;
    private Path s124OutputDir;
    private final List<S100SignatureAuditLog> auditLedger = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        auditLedger.clear();
        preProdKeystorePath = tempDir.resolve("ks_preprod").resolve("secom_preprod.jks");
        officialOhiKeystorePath = tempDir.resolve("ks_ohi").resolve("secom_ohi_official.jks");
        s124OutputDir = tempDir.resolve("generated_s124");
        Files.createDirectories(preProdKeystorePath.getParent());
        Files.createDirectories(officialOhiKeystorePath.getParent());
        Files.createDirectories(s124OutputDir);

        generateEcP384Keystore(
            preProdKeystorePath,
            TEST_KS_PASSWORD,
            "CN=PISAC PreProd S-100 SA Root, O=SHN Venezuela, C=VE",
            "CN=urn:mrn:iho:VE00:00570, O=SHN Venezuela, ST=DATA_PRODUCER, C=VE",
            "CN=PISAC PreProd SECOM Root, O=SHN Venezuela, C=VE",
            "CN=urn:mrn:iho:org:ve00:secom, O=SHN Venezuela, C=VE"
        );
        generateEcP384Keystore(
            officialOhiKeystorePath,
            TEST_KS_PASSWORD,
            "CN=IHO S-100 Scheme Administrator Root CA, O=International Hydrographic Organization, C=MC",
            "CN=urn:mrn:iho:VE00:00570, O=SHN Venezuela, ST=DATA_PRODUCER, C=VE",
            "CN=IHO SECOM Identity Registry Root CA, O=International Hydrographic Organization, C=MC",
            "CN=pisac.shn.gob.ve, O=SHN Venezuela, C=VE"
        );

        pingProperties.setGeneratedS124Folder(s124OutputDir.toString());
        pingProperties.getKeystore().setPath(preProdKeystorePath.toString());
        pingProperties.getKeystore().setPassword(TEST_KS_PASSWORD);

        when(auditLogRepository.save(any(S100SignatureAuditLog.class))).thenAnswer(inv -> {
            S100SignatureAuditLog entry = inv.getArgument(0);
            if (entry.getId() == null) {
                entry.setId(UUID.randomUUID());
            }
            auditLedger.add(entry);
            return entry;
        });
        when(auditLogRepository.findFiltered(any(), any(), any(), any(), any(Pageable.class))).thenAnswer(inv -> {
            SignatureOperationType opFilter = inv.getArgument(0);
            SignatureAuditStatus statusFilter = inv.getArgument(1);
            UUID batchFilter = inv.getArgument(2);
            UUID warningFilter = inv.getArgument(3);
            List<S100SignatureAuditLog> matches = auditLedger.stream()
                .filter(e -> opFilter == null || e.getOperationType() == opFilter)
                .filter(e -> statusFilter == null || e.getStatus() == statusFilter)
                .filter(e -> batchFilter == null || batchFilter.equals(e.getBatchId()))
                .filter(e -> warningFilter == null || warningFilter.equals(e.getWarningId()))
                .toList();
            return new PageImpl<>(matches);
        });
    }

    @Test
    void endToEndS100Part15AndSecomV1CrossCertificationWithSpatialTemporalFiltersAndOfficialKeystoreResign() throws Exception {
        Warning publishedWarning = buildPublishedCoastalWarning(15, 2026);
        Serie coastalSerie = publishedWarning.getSerie();

        when(serieRepository.checkIfServiceInstanceIsAvailable(INSTANCE_ES)).thenReturn(true);
        when(serieRepository.checkIfServiceInstanceIsAvailable(INSTANCE_EN)).thenReturn(true);
        when(serieRepository.findOneByNameIgnoreCase(argThat(name -> "ADVERTENCIA COSTERA VE".equalsIgnoreCase(name))))
            .thenReturn(Optional.of(coastalSerie));
        when(warningService.getWarningById(publishedWarning.getId())).thenReturn(publishedWarning);
        when(warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED))
            .thenReturn(List.of(publishedWarning.getId()));
        when(warningRepository.findById(publishedWarning.getId())).thenReturn(Optional.of(publishedWarning));

        final String intersectingWkt = "POLYGON((-67.05 10.55,-66.85 10.55,-66.85 10.72,-67.05 10.72,-67.05 10.55))";
        final String disjointWkt = "POLYGON((-62.50 10.00,-62.00 10.00,-62.00 10.50,-62.50 10.50,-62.50 10.00))";

        when(secomWarningSpatialRepository.findPublishedWarnings(
            eq(coastalSerie.getId()), any(), any(), any(), any(), anyInt(), anyInt()
        )).thenAnswer(inv -> {
            String wkt4326 = inv.getArgument(2);
            Instant validFrom = inv.getArgument(3);
            Instant validTo = inv.getArgument(4);
            if (wkt4326 != null && wkt4326.contains("-62.5")) {
                return new SecomFilteredWarningsPage(List.of(), 0);
            }
            if (validTo != null && validTo.isBefore(publishedWarning.getPublicationTime())) {
                return new SecomFilteredWarningsPage(List.of(), 0);
            }
            if (validFrom != null && validFrom.isAfter(Instant.parse("2027-01-15T00:00:00Z"))) {
                return new SecomFilteredWarningsPage(List.of(), 0);
            }
            return new SecomFilteredWarningsPage(List.of(publishedWarning), 1);
        });

        // 1) Publicacion: genera Exchange Sets bilingues (ES y EN) y registra PUBLISH en s100_signature_audit_log
        secomService.generatePublishedExchangeSetFile(
            s124OutputDir.toString(), publishedWarning, "aprobador.cert@shn.gob.ve"
        );
        assertThat(auditLedger).hasSize(2);
        assertThat(auditLedger)
            .extracting(S100SignatureAuditLog::getDatasetIdentifier)
            .containsExactly("124VE00C001526E", "124VE00C001526S");

        // 2) Contrato M2M /v1/ping (IEC 63173-2 / SECOMLib, sin autenticacion interactiva)
        String pingJson = mockMvc.perform(get("/secom/{id}/v1/ping", INSTANCE_ES))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn().getResponse().getContentAsString();
        assertThat(pingJson).isEqualTo("{}");
        PingResponseObject pingObj = objectMapper.readValue(pingJson, PingResponseObject.class);
        assertThat(pingObj.getLastPrivateInteractionTime()).isNull();

        // 3) Contrato M2M /v1/capability (getSummary: true, S124, S100_ExchangeSet)
        String capabilityJson = mockMvc.perform(get("/secom/{id}/v1/capability", INSTANCE_ES))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn().getResponse().getContentAsString();
        CapabilityResponseObject capabilityObj = objectMapper.readValue(capabilityJson, CapabilityResponseObject.class);
        assertThat(capabilityObj.getCapability()).hasSize(1);
        CapabilityObject cap = capabilityObj.getCapability().get(0);
        assertThat(cap.getDataProductType()).isEqualTo(SECOM_DataProductType.S124);
        assertThat(cap.getContainerType()).isEqualTo(ContainerTypeEnum.S100_ExchangeSet);
        assertThat(cap.getImplementedInterfaces().getGet()).isTrue();
        assertThat(cap.getImplementedInterfaces().getGetSummary()).isTrue();

        // 4) Contrato M2M /v1/object/summary sin filtros y con filtros espaciales WKT (EPSG:4326) y temporales UTC
        String summaryUnfilteredJson = mockMvc.perform(get("/secom/{id}/v1/object/summary", INSTANCE_ES))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        GetSummaryResponseObject summaryUnfiltered = objectMapper.readValue(
            summaryUnfilteredJson, GetSummaryResponseObject.class
        );
        assertThat(summaryUnfiltered.getPagination().getTotalItems()).isEqualTo(1);
        assertThat(summaryUnfiltered.getSummaryObject()).hasSize(1);
        SummaryObject summaryItem = summaryUnfiltered.getSummaryObject().get(0);
        assertThat(summaryItem.getDataReference()).isEqualTo(publishedWarning.getId());
        assertThat(summaryItem.getDataProductType()).isEqualTo(SECOM_DataProductType.S124);
        assertThat(summaryItem.getContainerType()).isEqualTo(ContainerTypeEnum.S100_ExchangeSet);
        assertThat(summaryItem.getDataProtection()).isFalse();
        assertThat(summaryItem.getDataCompression()).isFalse();
        assertThat(summaryItem.getInfo_identifier()).isEqualTo("124VE00C001526S");
        assertThat(summaryItem.getInfo_status()).isEqualTo(InfoStatusEnum.PRESENT.getValue());
        assertThat(summaryItem.getInfo_productVersion()).isEqualTo("2.0.0");
        assertThat(summaryItem.getInfo_size()).isPositive();
        assertThat(summaryItem.getInfo_lastModifiedDate()).isNotNull();

        String summaryFilteredHitJson = mockMvc.perform(get("/secom/{id}/v1/object/summary", INSTANCE_ES)
                .param("geometry", intersectingWkt)
                .param("validFrom", "20261201T000000Z")
                .param("validTo", "20261231T235959Z"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        GetSummaryResponseObject summaryHit = objectMapper.readValue(
            summaryFilteredHitJson, GetSummaryResponseObject.class
        );
        assertThat(summaryHit.getSummaryObject()).hasSize(1);

        String summaryDisjointJson = mockMvc.perform(get("/secom/{id}/v1/object/summary", INSTANCE_ES)
                .param("geometry", disjointWkt))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        GetSummaryResponseObject summaryDisjoint = objectMapper.readValue(
            summaryDisjointJson, GetSummaryResponseObject.class
        );
        assertThat(summaryDisjoint.getSummaryObject()).isEmpty();
        assertThat(summaryDisjoint.getPagination().getTotalItems()).isZero();

        // 5) Contrato M2M /v1/object sin filtros, por dataReference, con filtros espaciales/temporales y verificacion criptografica
        X509Certificate preProdS100Root = loadCertificate(preProdKeystorePath, "s100_root");
        X509Certificate preProdS100Leaf = loadCertificate(preProdKeystorePath, "shn");
        X509Certificate preProdSecomRoot = loadCertificate(preProdKeystorePath, "secom_root");
        X509Certificate preProdSecomLeaf = loadCertificate(preProdKeystorePath, "ping_secom");

        verifyFullSecomAndS100ExchangeSet(
            INSTANCE_ES,
            null,
            null,
            null,
            null,
            "124VE00C001526S",
            preProdSecomLeaf,
            preProdSecomRoot,
            preProdS100Leaf,
            preProdS100Root
        );
        verifyFullSecomAndS100ExchangeSet(
            INSTANCE_EN,
            publishedWarning.getId(),
            intersectingWkt,
            "2026-12-01T00:00:00Z",
            "2026-12-31T23:59:59Z",
            "124VE00C001526E",
            preProdSecomLeaf,
            preProdSecomRoot,
            preProdS100Leaf,
            preProdS100Root
        );

        String objectDisjointJson = mockMvc.perform(get("/secom/{id}/v1/object", INSTANCE_ES)
                .param("geometry", disjointWkt)
                .param("validFrom", "20261201T000000Z")
                .param("validTo", "20261231T235959Z"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        GetResponseObject objectDisjoint = objectMapper.readValue(objectDisjointJson, GetResponseObject.class);
        assertThat(objectDisjoint.getDataResponseObject()).isEmpty();
        assertThat(objectDisjoint.getPagination().getTotalItems()).isZero();

        // 6) Rotacion en caliente al keystore oficial OHI y re-firma masiva via POST /admin-api/secom/resign-published
        pingProperties.getKeystore().setPath(officialOhiKeystorePath.toString());
        String functionalAdminJwt = PingJwtTestSupport.bearerFunctionalAdmin("admin.certificacion@shn.gob.ve");

        String resignResponseJson = mockMvc.perform(post("/admin-api/secom/resign-published")
                .headers(PingJwtTestSupport.authHeader(functionalAdminJwt)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.eligibleWarningsCount").value(1))
            .andExpect(jsonPath("$.packagesResignedSuccess").value(2))
            .andExpect(jsonPath("$.packagesFailedCount").value(0))
            .andReturn().getResponse().getContentAsString();
        JsonNode resignNode = objectMapper.readTree(resignResponseJson);
        UUID batchId = UUID.fromString(resignNode.path("batchId").asText());

        X509Certificate ohiS100Root = loadCertificate(officialOhiKeystorePath, "s100_root");
        X509Certificate ohiS100Leaf = loadCertificate(officialOhiKeystorePath, "shn");
        X509Certificate ohiSecomRoot = loadCertificate(officialOhiKeystorePath, "secom_root");
        X509Certificate ohiSecomLeaf = loadCertificate(officialOhiKeystorePath, "ping_secom");
        assertThat(ohiS100Leaf.getSerialNumber()).isNotEqualTo(preProdS100Leaf.getSerialNumber());
        assertThat(ohiSecomLeaf.getSerialNumber()).isNotEqualTo(preProdSecomLeaf.getSerialNumber());

        // 7) Verificacion de bitacora s100_signature_audit_log via GET /admin-api/secom/signature-audit
        mockMvc.perform(get("/admin-api/secom/signature-audit")
                .param("operationType", "RESIGN")
                .param("batchId", batchId.toString())
                .headers(PingJwtTestSupport.authHeader(functionalAdminJwt)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2))
            .andExpect(jsonPath("$.content[0].operationType").value("RESIGN"))
            .andExpect(jsonPath("$.content[0].status").value("SUCCESS"))
            .andExpect(jsonPath("$.content[0].s100SigningAlgorithm").value("SHA384withECDSA"))
            .andExpect(jsonPath("$.content[0].secomSigningAlgorithm").value("SHA2_384_WITH_ECDSA"))
            .andExpect(jsonPath("$.content[0].s100CertSerial")
                .value(ohiS100Leaf.getSerialNumber().toString(16).toUpperCase(Locale.ROOT)));

        // 8) Los paquetes servidos tras la re-firma validan criptograficamente con el certificado oficial OHI
        byte[] rotatedZipEs = verifyFullSecomAndS100ExchangeSet(
            INSTANCE_ES,
            publishedWarning.getId(),
            null,
            null,
            null,
            "124VE00C001526S",
            ohiSecomLeaf,
            ohiSecomRoot,
            ohiS100Leaf,
            ohiS100Root
        );
        assertThat(rotatedZipEs).isNotEmpty();
    }

    private byte[] verifyFullSecomAndS100ExchangeSet(
        String serviceInstanceId,
        UUID dataReference,
        String geometryWkt,
        String validFrom,
        String validTo,
        String expectedDatasetId,
        X509Certificate expectedSecomLeaf,
        X509Certificate expectedSecomRoot,
        X509Certificate expectedS100Leaf,
        X509Certificate expectedS100Root
    ) throws Exception {
        var reqBuilder = get("/secom/{id}/v1/object", serviceInstanceId);
        if (dataReference != null) {
            reqBuilder.param("dataReference", dataReference.toString());
        }
        if (geometryWkt != null) {
            reqBuilder.param("geometry", geometryWkt);
        }
        if (validFrom != null) {
            reqBuilder.param("validFrom", validFrom);
        }
        if (validTo != null) {
            reqBuilder.param("validTo", validTo);
        }

        String rawHttpJson = mockMvc.perform(reqBuilder)
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertNormativeHygiene(
            stripBase64PayloadsFromSecomJson(rawHttpJson),
            "SECOM /v1/object JSON (" + serviceInstanceId + ")"
        );

        // Verifica que en el JSON de cable no viaje responseText nulo, que el algoritmo sea ecdsa-384-sha2
        // y que el campo data sea Base64 simple del .ZIP (cabecera PK\x03\x04)
        JsonNode wireRoot = objectMapper.readTree(rawHttpJson);
        assertThat(wireRoot.has("responseText")).isFalse();
        assertThat(wireRoot.at("/dataResponseObject/0/exchangeMetadata/digitalSignatureReference").asText())
            .isEqualTo("ecdsa-384-sha2");
        byte[] wireDecodedZip = Base64.getDecoder().decode(wireRoot.at("/dataResponseObject/0/data").asText());
        assertThat(wireDecodedZip).startsWith((byte) 0x50, (byte) 0x4B, (byte) 0x03, (byte) 0x04);

        // Deserializacion estricta con el modelo oficial SECOMLib (IEC 63173-2; inicializa responseText="" por defecto)
        GetResponseObject getResponse = objectMapper.readValue(rawHttpJson, GetResponseObject.class);
        assertThat(getResponse.getResponseText()).isNullOrEmpty();
        assertThat(getResponse.getDataResponseObject()).hasSize(1);

        DataResponseObject dataObj = getResponse.getDataResponseObject().get(0);
        SECOM_ExchangeMetadataObject metadata = dataObj.getExchangeMetadata();
        assertThat(metadata.getDataProtection()).isFalse();
        assertThat(metadata.getProtectionScheme()).isEqualTo("SECOM");
        assertThat(metadata.getCompressionFlag()).isFalse();
        assertThat(metadata.getDigitalSignatureReference()).isEqualTo(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA);

        DigitalSignatureValue sigValue = metadata.getDigitalSignatureValue();
        assertThat(sigValue.getPublicCertificate()).isNotBlank().doesNotContain("-----BEGIN");
        X509Certificate secomLeafFromWire = SecomPemUtils.getCertFromPem(sigValue.getPublicCertificate());
        assertNormativeHygiene(secomLeafFromWire.getSubjectX500Principal().getName(), "SECOM X.509 Subject");
        assertNormativeHygiene(secomLeafFromWire.getIssuerX500Principal().getName(), "SECOM X.509 Issuer");
        assertThat(secomLeafFromWire.getSerialNumber()).isEqualTo(expectedSecomLeaf.getSerialNumber());
        assertThat(secomLeafFromWire.getPublicKey()).isInstanceOf(ECPublicKey.class);
        assertThat(((ECPublicKey) secomLeafFromWire.getPublicKey()).getParams().getOrder().bitLength()).isEqualTo(384);

        KeyStore secomTrustStore = buildSingleRootTrustStore("secom_root", expectedSecomRoot);
        secomLeafFromWire.checkValidity();
        assertThat(PkiUtils.verifyCertificateChain(secomLeafFromWire, secomTrustStore)).isTrue();

        String expectedThumbprint = SecomPemUtils.getCertThumbprint(expectedSecomRoot, "SHA-1");
        assertThat(sigValue.getPublicRootCertificateThumbprint()).isEqualTo(expectedThumbprint);

        byte[] rawZipBytes = Base64.getDecoder().decode(new String(dataObj.getData(), StandardCharsets.UTF_8));
        assertThat(rawZipBytes).hasSizeGreaterThan(4);
        assertThat(rawZipBytes[0]).isEqualTo((byte) 0x50);
        assertThat(rawZipBytes[1]).isEqualTo((byte) 0x4B);
        assertThat(rawZipBytes[2]).isEqualTo((byte) 0x03);
        assertThat(rawZipBytes[3]).isEqualTo((byte) 0x04);

        byte[] secomSignatureBytes = DatatypeConverter.parseHexBinary(sigValue.getDigitalSignature());
        Signature secomVerifier = Signature.getInstance(DigitalSignatureAlgorithmEnum.SHA2_384_WITH_ECDSA.getValue());
        secomVerifier.initVerify(secomLeafFromWire.getPublicKey());
        secomVerifier.update(rawZipBytes);
        assertThat(secomVerifier.verify(secomSignatureBytes)).isTrue();

        // Prueba de integridad ante alteracion de 1 bit del .ZIP
        byte[] tamperedZip = rawZipBytes.clone();
        tamperedZip[tamperedZip.length - 1] ^= 0x01;
        secomVerifier.initVerify(secomLeafFromWire.getPublicKey());
        secomVerifier.update(tamperedZip);
        assertThat(secomVerifier.verify(secomSignatureBytes)).isFalse();

        // Extraccion y certificacion interna S-100 Ed. 5.2.0 Parte 15
        Map<String, byte[]> zipEntries = unzipEntries(rawZipBytes);
        String expectedGmlEntry = "S100_ROOT/S-124/DATASET_FILES/" + expectedDatasetId + ".gml";
        assertThat(zipEntries.keySet()).containsExactlyInAnyOrder(
            "S100_ROOT/CATALOG.XML",
            "S100_ROOT/CATALOG.SIGN",
            expectedGmlEntry
        );

        byte[] catalogXmlBytes = zipEntries.get("S100_ROOT/CATALOG.XML");
        byte[] catalogSignBytes = zipEntries.get("S100_ROOT/CATALOG.SIGN");
        byte[] gmlBytes = zipEntries.get(expectedGmlEntry);

        String catalogXmlText = new String(catalogXmlBytes, StandardCharsets.UTF_8);
        String catalogSignText = new String(catalogSignBytes, StandardCharsets.UTF_8);
        String gmlText = new String(gmlBytes, StandardCharsets.UTF_8);
        assertNormativeHygiene(stripBase64ElementsFromXml(catalogXmlText), "CATALOG.XML (" + expectedDatasetId + ")");
        assertNormativeHygiene(stripBase64ElementsFromXml(catalogSignText), "CATALOG.SIGN (" + expectedDatasetId + ")");
        assertNormativeHygiene(gmlText, expectedGmlEntry);

        Document catalogDoc = parseXmlSecure(catalogXmlBytes);
        Document catalogSignDoc = parseXmlSecure(catalogSignBytes);
        Document gmlDoc = parseXmlSecure(gmlBytes);

        // Verifica StandaloneDigitalSignature en CATALOG.SIGN sobre los bytes crudos de CATALOG.XML
        Element signRoot = catalogSignDoc.getDocumentElement();
        assertThat(signRoot.getLocalName()).isEqualTo("StandaloneDigitalSignature");
        assertThat(signRoot.getNamespaceURI()).isEqualTo(S100_SE_NS);

        NodeList filenameNodes = signRoot.getElementsByTagNameNS(S100_SE_NS, "filename");
        assertThat(filenameNodes.getLength()).isEqualTo(1);
        assertThat(filenameNodes.item(0).getTextContent().trim()).isEqualTo("CATALOG.XML");

        Element catalogSigEl = (Element) signRoot.getElementsByTagNameNS(S100_SE_NS, "digitalSignature").item(0);
        assertThat(catalogSigEl).isNotNull();
        assertThat(catalogSigEl.getAttribute("certificateRef")).isEqualTo("shn");
        byte[] catalogSigDer = Base64.getDecoder().decode(catalogSigEl.getTextContent().trim());
        assertThat(catalogSigDer[0]).isEqualTo((byte) 0x30);

        // Extrae certificados X.509 embebidos en CATALOG.XML y valida su cadena PKIX
        Element xcRoot = catalogDoc.getDocumentElement();
        assertThat(xcRoot.getNamespaceURI()).isEqualTo(S100_XC_NS);
        assertThat(xcRoot.getLocalName()).isEqualTo("S100_ExchangeCatalogue");

        Element saCertEl = (Element) xcRoot.getElementsByTagNameNS(S100_SE_NS, "schemeAdministrator").item(0);
        assertThat(saCertEl).isNotNull();
        Element dsCertEl = (Element) xcRoot.getElementsByTagNameNS(S100_SE_NS, "certificate").item(0);
        assertThat(dsCertEl).isNotNull();

        X509Certificate embeddedS100Leaf = SecomPemUtils.getCertFromPem(dsCertEl.getTextContent().trim());
        assertNormativeHygiene(embeddedS100Leaf.getSubjectX500Principal().getName(), "S-100 X.509 Subject");
        assertNormativeHygiene(embeddedS100Leaf.getIssuerX500Principal().getName(), "S-100 X.509 Issuer");
        assertThat(embeddedS100Leaf.getSerialNumber()).isEqualTo(expectedS100Leaf.getSerialNumber());
        assertThat(embeddedS100Leaf.getSubjectX500Principal().getName())
            .contains("CN=urn:mrn:iho:VE00:00570", "ST=DATA_PRODUCER");
        KeyStore s100TrustStore = buildSingleRootTrustStore("s100_root", expectedS100Root);
        assertThat(PkiUtils.verifyCertificateChain(embeddedS100Leaf, s100TrustStore)).isTrue();

        Signature s100CatalogVerifier = Signature.getInstance("SHA384withECDSA");
        s100CatalogVerifier.initVerify(embeddedS100Leaf.getPublicKey());
        s100CatalogVerifier.update(catalogXmlBytes);
        assertThat(s100CatalogVerifier.verify(catalogSigDer)).isTrue();

        // Verifica <XC:version>2.0.0</XC:version>, <XC:issueDate> en UTC y firma Base64 DER del .gml
        String specVersion = xcRoot.getElementsByTagNameNS(S100_XC_NS, "version")
            .item(0).getTextContent().trim();
        assertThat(specVersion).isEqualTo("2.0.0");

        String catalogIssueDate = xcRoot.getElementsByTagNameNS(S100_XC_NS, "issueDate")
            .item(0).getTextContent().trim();
        assertThat(catalogIssueDate).isEqualTo(LocalDate.now(ZoneOffset.UTC).toString());

        String fileNameUri = xcRoot.getElementsByTagNameNS(S100_XC_NS, "fileName")
            .item(0).getTextContent().trim();
        assertThat(fileNameUri).isEqualTo("file:/S-124/DATASET_FILES/" + expectedDatasetId + ".gml");

        Element gmlSigEl = (Element) xcRoot.getElementsByTagNameNS(S100_SE_NS, "S100_SE_DigitalSignature").item(0);
        assertThat(gmlSigEl).isNotNull();
        assertThat(gmlSigEl.getAttribute("certificateRef")).isEqualTo("shn");
        byte[] gmlSigDer = Base64.getDecoder().decode(gmlSigEl.getTextContent().trim());
        assertThat(gmlSigDer[0]).isEqualTo((byte) 0x30);

        Signature s100GmlVerifier = Signature.getInstance("SHA384withECDSA");
        s100GmlVerifier.initVerify(embeddedS100Leaf.getPublicKey());
        s100GmlVerifier.update(gmlBytes);
        assertThat(s100GmlVerifier.verify(gmlSigDer)).isTrue();

        // Verifica estructura GML S-124 v2.0.0 y CRS EPSG:4326
        assertThat(gmlDoc.getDocumentElement().getLocalName()).isEqualTo("Dataset");
        assertThat(gmlText).contains("http://www.opengis.net/def/crs/EPSG/0/4326");

        return rawZipBytes;
    }

    private static KeyStore buildSingleRootTrustStore(String alias, X509Certificate rootCert) throws Exception {
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        trustStore.setCertificateEntry(alias, rootCert);
        return trustStore;
    }

    private static String stripBase64PayloadsFromSecomJson(String json) {
        return json
            .replaceAll("\"data\"\\s*:\\s*\"[^\"]*\"", "\"data\":\"<BASE64_ZIP>\"")
            .replaceAll("\"publicCertificate\"\\s*:\\s*\"[^\"]*\"", "\"publicCertificate\":\"<BASE64_CERT>\"");
    }

    private static String stripBase64ElementsFromXml(String xml) {
        return xml.replaceAll(
            "<S100SE:(certificate|schemeAdministrator|digitalSignature|S100_SE_DigitalSignature)([^>]*)>[^<]*</S100SE:\\1>",
            "<S100SE:$1$2><BASE64_DER></S100SE:$1>"
        );
    }

    private static void assertNormativeHygiene(String payload, String artifactLabel) {
        assertThat(payload)
            .as("Higiene normativa OHI S-100/SECOM en " + artifactLabel)
            .doesNotContainIgnoringCase("OCHINA")
            .doesNotContainPattern("(?i)\\bDHN\\b")
            .doesNotContainIgnoringCase("urn:mrn:mcp")
            .doesNotContainIgnoringCase("en vigor");
    }

    private static Document parseXmlSecure(byte[] xmlBytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
    }

    private static Warning buildPublishedCoastalWarning(int number, int year) {
        MaritimeService service = MaritimeService.builder()
            .name("SHN Venezuela")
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

        // Poligono frente a La Guaira en EPSG:3857 (aprox. -66.95, 10.62 en WGS-84)
        Coordinate[] ring = new Coordinate[]{
            new Coordinate(-7455000, 1187000),
            new Coordinate(-7448000, 1187000),
            new Coordinate(-7448000, 1193000),
            new Coordinate(-7455000, 1187000)
        };
        Polygon polygon = GEOMETRY_FACTORY_3857.createPolygon(ring);

        Set<Feature> geometries = new LinkedHashSet<>();
        geometries.add(Feature.builder().geometry(polygon).build());

        Set<LocalizedText> info = new LinkedHashSet<>();
        info.add(LocalizedText.builder()
            .language("es")
            .text("Advertencia nautica en vigencia: boya cardinal norte fuera de posicion en La Guaira.")
            .build());
        info.add(LocalizedText.builder()
            .language("en")
            .text("Navigational warning in force: north cardinal buoy off station off La Guaira.")
            .build());

        TreeSet<FixedDateRange> dateRanges = new TreeSet<>();
        dateRanges.add(FixedDateRange.builder()
            .position(1)
            .dateStart(LocalDate.of(2026, 12, 10))
            .dateEnd(LocalDate.of(2027, 1, 10))
            .timezone("UTC")
            .build());

        FeaturePart part = FeaturePart.builder()
            .position(1)
            .geometries(geometries)
            .information(info)
            .fixedDateRanges(dateRanges)
            .warningHazardTypeDetails(Set.of(WarningHazardTypeDetails.BUOY_OFF_POSITION))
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
            .publicationTime(Instant.parse("2026-12-10T14:30:00Z"))
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .approvedBy(ServiceUser.builder().id(UUID.randomUUID()).email("aprobador.cert@shn.gob.ve").build())
            .featureParts(parts)
            .build();
    }

    private static X509Certificate loadCertificate(Path ksPath, String alias) throws Exception {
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

    private static void generateEcP384Keystore(
        Path ksFile,
        String password,
        String s100RootDn,
        String s100LeafDn,
        String secomRootDn,
        String secomLeafDn
    ) throws Exception {
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Path work = ksFile.getParent();
        createSignedEcPair(keytool, ksFile, work, password, "s100_root", s100RootDn, "shn", s100LeafDn);
        createSignedEcPair(keytool, ksFile, work, password, "secom_root", secomRootDn, "ping_secom", secomLeafDn);
    }

    private static void createSignedEcPair(
        String keytool,
        Path ksFile,
        Path work,
        String password,
        String rootAlias,
        String rootDname,
        String leafAlias,
        String leafDname
    ) throws Exception {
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
}
