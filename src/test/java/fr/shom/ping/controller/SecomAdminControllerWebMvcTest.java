package fr.shom.ping.controller;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.SecomKeystoreUnavailableException;
import fr.shom.ping.exception.SecomResignConflictException;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.dto.PageableSummaryDto;
import fr.shom.ping.model.dto.PublicCertificateSummaryDto;
import fr.shom.ping.model.dto.S100SignatureAuditEntryDto;
import fr.shom.ping.model.dto.SecomCertificatesStatusDto;
import fr.shom.ping.model.dto.SecomResignResultDto;
import fr.shom.ping.model.enums.CertificateValidityStatus;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.service.S100SignatureAuditService;
import fr.shom.ping.service.SecomService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-005 §6.1): pruebas @WebMvcTest de RBAC functional-admin, opacidad criptografica, 409 Conflict y PageResponseDto
@WebMvcTest(controllers = SecomAdminController.class)
class SecomAdminControllerWebMvcTest extends AbstractPingWebMvcTest {

    @MockitoBean
    private SecomService secomService;

    @MockitoBean
    private S100SignatureAuditService s100SignatureAuditService;

    @Test
    void endpointsRejectAnonymousPublicUserServiceUserExpiredAndUntrustedTokens() throws Exception {
        // 1) Sin token (anonimo) -> 403 Forbidden conforme a PingApiKeycloakSecurityConfig (Http403ForbiddenEntryPoint)
        mockMvc.perform(get("/admin-api/secom/certificates-status")).andExpect(status().isForbidden());
        mockMvc.perform(post("/admin-api/secom/resign-published")).andExpect(status().isForbidden());
        mockMvc.perform(get("/admin-api/secom/signature-audit")).andExpect(status().isForbidden());

        // 2) Token expirado y emisor no confiable -> 401
        String expiredToken = PingJwtTestSupport.bearerExpiredFunctionalAdmin("admin@shn.gob.ve");
        String untrustedToken = PingJwtTestSupport.bearerUntrustedIssuer("admin@shn.gob.ve");
        mockMvc.perform(post("/admin-api/secom/resign-published")
            .headers(PingJwtTestSupport.authHeader(expiredToken))).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/admin-api/secom/resign-published")
            .headers(PingJwtTestSupport.authHeader(untrustedToken))).andExpect(status().isUnauthorized());

        // 3) Usuario publico (ping-public) y service-user (ping-pro, incluso si tuviera roles de servicio) -> 403
        String publicUser = PingJwtTestSupport.bearerPublicUser("navegante@correo.com");
        String serviceUser = PingJwtTestSupport.bearerServiceUser("operador@shn.gob.ve");

        for (String forbiddenBearer : List.of(publicUser, serviceUser)) {
            mockMvc.perform(get("/admin-api/secom/certificates-status")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
            mockMvc.perform(post("/admin-api/secom/resign-published")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
            mockMvc.perform(get("/admin-api/secom/signature-audit")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
        }

        verify(secomService, never()).getCertificatesStatus();
        verify(secomService, never()).resignAllPublishedWarnings(any());
        verifyNoInteractions(s100SignatureAuditService);
    }

    @Test
    void certificatesStatusExposesOnlyPublicX509MetadataWithZeroPathsOrSecrets() throws Exception {
        PublicCertificateSummaryDto s100Cert = new PublicCertificateSummaryDto(
            "S100_SIGNING",
            "shn",
            true,
            "CN=urn:mrn:iho:VE00:00570,ST=DATA_PRODUCER,O=SHN Venezuela,C=VE",
            "CN=IHO SA Root,O=IHO,C=MC",
            "4A9F01",
            Instant.parse("2026-12-01T00:00:00Z"),
            Instant.parse("2027-12-01T00:00:00Z"),
            "SHA384withECDSA",
            "EC (384 bits)",
            "A".repeat(64),
            CertificateValidityStatus.VALID,
            351L
        );
        SecomCertificatesStatusDto statusDto = new SecomCertificatesStatusDto(
            Instant.parse("2026-12-15T20:00:00Z"),
            true,
            false,
            "SHA384withECDSA",
            "SHA2_384_WITH_ECDSA",
            null,
            List.of(s100Cert)
        );
        when(secomService.getCertificatesStatus()).thenReturn(statusDto);

        MvcResult mvcResult = mockMvc.perform(get("/admin-api/secom/certificates-status")
                .headers(PingJwtTestSupport.authHeader(PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve"))))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.keystoreAvailable").value(true))
            .andExpect(jsonPath("$.embeddedTestKeystore").value(false))
            .andExpect(jsonPath("$.certificates[0].alias").value("shn"))
            .andExpect(jsonPath("$.certificates[0].serialNumberHex").value("4A9F01"))
            .andExpect(jsonPath("$.certificates[0].validityStatus").value("VALID"))
            .andReturn();

        String rawJson = mvcResult.getResponse().getContentAsString();
        assertThat(rawJson)
            .doesNotContain("keystorePath")
            .doesNotContain("password")
            .doesNotContain("privateKey")
            .doesNotContain("/DATA/")
            .doesNotContain(".jks")
            .doesNotContain(".p12");
    }

    @Test
    void resignPublishedReturnsSummaryForFunctionalAdminAnd409Or503WithSymbolicCodes() throws Exception {
        UUID batchId = UUID.randomUUID();
        SecomResignResultDto summary = new SecomResignResultDto(
            batchId,
            Instant.parse("2026-12-15T20:00:00Z"),
            Instant.parse("2026-12-15T20:00:02Z"),
            2000L,
            "admin@shn.gob.ve",
            false,
            5,
            3,
            2,
            6,
            0,
            "4A9F01",
            "CN=urn:mrn:iho:VE00:00570,ST=DATA_PRODUCER,O=SHOMAR Venezuela,C=VE",
            "A".repeat(64),
            "8B12CC",
            "CN=PISAC SECOM,O=SHOMAR Venezuela,C=VE",
            "B".repeat(64),
            List.of()
        );
        when(secomService.resignAllPublishedWarnings(eq("admin@shn.gob.ve"))).thenReturn(summary);

        String adminBearer = PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve");

        mockMvc.perform(post("/admin-api/secom/resign-published")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.batchId").value(batchId.toString()))
            .andExpect(jsonPath("$.triggeredBy").value("admin@shn.gob.ve"))
            .andExpect(jsonPath("$.packagesResignedSuccess").value(6))
            .andExpect(jsonPath("$.skippedNonS124WarningsCount").value(2))
            .andExpect(jsonPath("$.packagesFailedCount").value(0));

        // 409 Conflict con clave simbolica intacta (inmune a server.error.include-message=never)
        doThrow(new SecomResignConflictException()).when(secomService).resignAllPublishedWarnings(any());
        mockMvc.perform(post("/admin-api/secom/resign-published")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.status").value(409))
            .andExpect(jsonPath("$.code").value("secom.resign.already-in-progress"))
            .andExpect(jsonPath("$.message").value("secom.resign.already-in-progress"));

        // 503 Service Unavailable cuando falla pre-flight del keystore sin filtrar rutas ni secretos
        doThrow(new SecomKeystoreUnavailableException(SecomKeystoreUnavailableException.CODE_UNAVAILABLE))
            .when(secomService).resignAllPublishedWarnings(any());
        mockMvc.perform(post("/admin-api/secom/resign-published")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.status").value(503))
            .andExpect(jsonPath("$.code").value("secom.keystore.unavailable"));
    }

    @Test
    void signatureAuditReturnsStablePageResponseDtoAndValidatesFilterParameters() throws Exception {
        UUID entryId = UUID.randomUUID();
        UUID warningId = UUID.randomUUID();
        S100SignatureAuditEntryDto entry = new S100SignatureAuditEntryDto(
            entryId,
            null,
            Instant.parse("2026-12-15T19:30:00Z"),
            warningId,
            "ADVERTENCIA COSTERA VE 5/26",
            "es",
            "124VE00C000526S",
            SignatureOperationType.PUBLISH,
            SignatureAuditStatus.SUCCESS,
            "a".repeat(96),
            "b".repeat(64),
            "4A9F01",
            "CN=urn:mrn:iho:VE00:00570",
            "A".repeat(64),
            "8B12CC",
            "CN=PISAC SECOM",
            "B".repeat(64),
            "SHA384withECDSA",
            "SHA2_384_WITH_ECDSA",
            "aprobador@shn.gob.ve",
            null,
            null
        );
        PageResponseDto<S100SignatureAuditEntryDto> pageResponse = new PageResponseDto<>(
            List.of(entry),
            1,
            1L,
            0,
            20,
            new PageableSummaryDto(0, 20),
            true,
            true
        );
        when(s100SignatureAuditService.searchAuditLog(
            eq(SignatureOperationType.PUBLISH),
            eq(SignatureAuditStatus.SUCCESS),
            isNull(),
            isNull(),
            eq(0),
            eq(20)
        )).thenReturn(pageResponse);

        String adminBearer = PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve");

        mockMvc.perform(get("/admin-api/secom/signature-audit")
                .param("page", "0")
                .param("size", "20")
                .param("operationType", "PUBLISH")
                .param("status", "SUCCESS")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.totalPages").value(1))
            .andExpect(jsonPath("$.pageable.pageNumber").value(0))
            .andExpect(jsonPath("$.pageable.pageSize").value(20))
            .andExpect(jsonPath("$.first").value(true))
            .andExpect(jsonPath("$.last").value(true))
            .andExpect(jsonPath("$.content[0].datasetIdentifier").value("124VE00C000526S"));

        // Enum invalido -> 400 con codigo simbolico
        mockMvc.perform(get("/admin-api/secom/signature-audit")
                .param("operationType", "INVALID_OP")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("secom.audit.invalid-filter"));

        // Tamano de pagina fuera de rango -> 400 con codigo simbolico
        when(s100SignatureAuditService.searchAuditLog(any(), any(), any(), any(), anyInt(), eq(101)))
            .thenThrow(new BadRequestException(S100SignatureAuditService.INVALID_FILTER_CODE));
        mockMvc.perform(get("/admin-api/secom/signature-audit")
                .param("size", "101")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("secom.audit.invalid-filter"));
    }
}
