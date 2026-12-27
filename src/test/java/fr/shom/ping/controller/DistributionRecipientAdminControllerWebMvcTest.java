package fr.shom.ping.controller;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.DuplicateDistributionRecipientException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.dto.DistributionRecipientDto;
import fr.shom.ping.model.dto.DistributionRecipientUpsertDto;
import fr.shom.ping.model.dto.DistributionSerieOptionDto;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.dto.PageableSummaryDto;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.service.DistributionRecipientAdminService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-009 §7.1): pruebas @WebMvcTest de RBAC exclusivo functional-admin, CRUD y codigos simbolicos 400/404/409
@WebMvcTest(controllers = DistributionRecipientAdminController.class)
class DistributionRecipientAdminControllerWebMvcTest extends AbstractPingWebMvcTest {

    @MockitoBean
    private DistributionRecipientAdminService recipientAdminService;

    @Test
    void endpointsRejectAnonymousPublicUserServiceUserExpiredAndUntrustedTokens() throws Exception {
        UUID recipientId = UUID.randomUUID();
        String validBody = """
            {
              "name": "NAVAREA IV Coordinator",
              "email": "navarea4@nga.mil",
              "deliveryFormat": "BOTH",
              "active": true,
              "serieIds": ["11111111-1111-4111-8111-111111111111"]
            }
            """;

        // 1) Sin token -> 403 Forbidden
        mockMvc.perform(get("/admin-api/distribution-recipients")).andExpect(status().isForbidden());
        mockMvc.perform(get("/admin-api/distribution-recipients/eligible-series")).andExpect(status().isForbidden());
        mockMvc.perform(post("/admin-api/distribution-recipients")
            .contentType(MediaType.APPLICATION_JSON).content(validBody)).andExpect(status().isForbidden());
        mockMvc.perform(put("/admin-api/distribution-recipients/" + recipientId)
            .contentType(MediaType.APPLICATION_JSON).content(validBody)).andExpect(status().isForbidden());
        mockMvc.perform(patch("/admin-api/distribution-recipients/" + recipientId + "/active")
            .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}")).andExpect(status().isForbidden());
        mockMvc.perform(delete("/admin-api/distribution-recipients/" + recipientId)).andExpect(status().isForbidden());

        // 2) Token expirado o de emisor no confiable -> 401 Unauthorized
        String expiredToken = PingJwtTestSupport.bearerExpiredFunctionalAdmin("admin@shn.gob.ve");
        String untrustedToken = PingJwtTestSupport.bearerUntrustedIssuer("admin@shn.gob.ve");
        mockMvc.perform(get("/admin-api/distribution-recipients")
            .headers(PingJwtTestSupport.authHeader(expiredToken))).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/admin-api/distribution-recipients")
            .headers(PingJwtTestSupport.authHeader(untrustedToken))).andExpect(status().isUnauthorized());

        // 3) Usuario publico (ping-public) y service-user (ping-pro sin functional-admin) -> 403 Forbidden
        String publicUser = PingJwtTestSupport.bearerPublicUser("navegante@correo.com");
        String serviceUser = PingJwtTestSupport.bearerServiceUser("operador@shn.gob.ve");
        for (String forbiddenBearer : List.of(publicUser, serviceUser)) {
            mockMvc.perform(get("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
            mockMvc.perform(get("/admin-api/distribution-recipients/eligible-series")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
            mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))
                .contentType(MediaType.APPLICATION_JSON).content(validBody)).andExpect(status().isForbidden());
            mockMvc.perform(delete("/admin-api/distribution-recipients/" + recipientId)
                .headers(PingJwtTestSupport.authHeader(forbiddenBearer))).andExpect(status().isForbidden());
        }

        verifyNoInteractions(recipientAdminService);
    }

    @Test
    void crudEndpointsSucceedForFunctionalAdminAndPropagateAuthenticatedActor() throws Exception {
        UUID serieS124Id = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID seriePdfOnlyId = UUID.fromString("22222222-2222-4222-8222-222222222222");
        UUID recipientId = UUID.fromString("33333333-3333-4333-8333-333333333333");

        DistributionSerieOptionDto s124Option = new DistributionSerieOptionDto(
            serieS124Id,
            "SHOMAR - AN",
            "SHOMAR - NW",
            SerieType.COASTAL_NAVIGATIONAL_WARNING,
            true
        );
        DistributionSerieOptionDto pdfOption = new DistributionSerieOptionDto(
            seriePdfOnlyId,
            "AVISOS A LOS NAVEGANTES VE",
            "NOTICES TO MARINERS VE",
            SerieType.LOCAL_NOTICE_TO_MARINER,
            false
        );

        DistributionRecipientDto sampleDto = new DistributionRecipientDto(
            recipientId,
            "NAVAREA IV Coordinator",
            "navarea4@nga.mil",
            DistributionDeliveryFormat.BOTH,
            true,
            List.of(s124Option),
            Instant.parse("2026-12-21T20:00:00Z"),
            Instant.parse("2026-12-21T20:00:00Z"),
            "admin@shn.gob.ve",
            "admin@shn.gob.ve"
        );

        PageResponseDto<DistributionRecipientDto> pageResponse = new PageResponseDto<>(
            List.of(sampleDto),
            1,
            1L,
            0,
            20,
            new PageableSummaryDto(0, 20),
            true,
            true
        );

        when(recipientAdminService.listEligibleSeriesOptions()).thenReturn(List.of(s124Option, pdfOption));
        when(recipientAdminService.search(eq("navarea"), eq(true), eq(DistributionDeliveryFormat.BOTH), eq(0), eq(20)))
            .thenReturn(pageResponse);
        when(recipientAdminService.findById(recipientId)).thenReturn(sampleDto);
        when(recipientAdminService.create(any(DistributionRecipientUpsertDto.class), eq("admin@shn.gob.ve")))
            .thenReturn(sampleDto);
        when(recipientAdminService.update(eq(recipientId), any(DistributionRecipientUpsertDto.class), eq("admin@shn.gob.ve")))
            .thenReturn(sampleDto);
        when(recipientAdminService.updateActive(eq(recipientId), eq(false), eq("admin@shn.gob.ve")))
            .thenReturn(new DistributionRecipientDto(
                recipientId,
                sampleDto.name(),
                sampleDto.email(),
                sampleDto.deliveryFormat(),
                false,
                sampleDto.series(),
                sampleDto.createdAtUtc(),
                Instant.parse("2026-12-21T20:05:00Z"),
                sampleDto.createdBy(),
                "admin@shn.gob.ve"
            ));

        String adminBearer = PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve");

        mockMvc.perform(get("/admin-api/distribution-recipients/eligible-series")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("SHOMAR - AN"))
            .andExpect(jsonPath("$[0].englishS124Capable").value(true))
            .andExpect(jsonPath("$[1].englishS124Capable").value(false));

        mockMvc.perform(get("/admin-api/distribution-recipients")
                .param("page", "0")
                .param("size", "20")
                .param("search", "navarea")
                .param("active", "true")
                .param("deliveryFormat", "BOTH")
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].email").value("navarea4@nga.mil"))
            .andExpect(jsonPath("$.content[0].deliveryFormat").value("BOTH"));

        mockMvc.perform(get("/admin-api/distribution-recipients/" + recipientId)
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(recipientId.toString()));

        String upsertBody = """
            {
              "name": "NAVAREA IV Coordinator",
              "email": "navarea4@nga.mil",
              "deliveryFormat": "BOTH",
              "active": true,
              "serieIds": ["11111111-1111-4111-8111-111111111111"]
            }
            """;

        mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(upsertBody))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.email").value("navarea4@nga.mil"));

        mockMvc.perform(put("/admin-api/distribution-recipients/" + recipientId)
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(upsertBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(recipientId.toString()));

        mockMvc.perform(patch("/admin-api/distribution-recipients/" + recipientId + "/active")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.active").value(false));

        mockMvc.perform(delete("/admin-api/distribution-recipients/" + recipientId)
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isNoContent());

        verify(recipientAdminService).delete(recipientId);
    }

    @Test
    void controllerMaps409Conflict400BadRequestAnd404NotFoundToSymbolicCodes() throws Exception {
        String adminBearer = PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve");
        UUID missingId = UUID.randomUUID();
        String upsertBody = """
            {
              "name": "Duplicated Recipient",
              "email": "dup@example.org",
              "deliveryFormat": "S124",
              "active": true,
              "serieIds": ["22222222-2222-4222-8222-222222222222"]
            }
            """;

        // 1) 409 Conflict por correo duplicado
        when(recipientAdminService.create(any(DistributionRecipientUpsertDto.class), any()))
            .thenThrow(new DuplicateDistributionRecipientException());

        mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(upsertBody))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.status").value(409))
            .andExpect(jsonPath("$.code").value("distribution.recipient.email-already-exists"))
            .andExpect(jsonPath("$.message").value("distribution.recipient.email-already-exists"));

        // 1b) 409 Conflict ante colision concurrente de restriccion unica uk_distribution_recipient_email
        when(recipientAdminService.create(any(DistributionRecipientUpsertDto.class), any()))
            .thenThrow(new DataIntegrityViolationException("uk_distribution_recipient_email"));

        mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(upsertBody))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.status").value(409))
            .andExpect(jsonPath("$.code").value("distribution.recipient.email-already-exists"));

        // 2) 400 Bad Request por seleccion S124 pura sobre serie no elegible
        when(recipientAdminService.create(any(DistributionRecipientUpsertDto.class), any()))
            .thenThrow(new BadRequestException(DistributionRecipientAdminService.CODE_S124_UNSUPPORTED_SERIES));

        mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(upsertBody))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.code").value("distribution.recipient.s124-unsupported-series"));

        // 3) 400 Bad Request por Bean Validation (@NotEmpty serieIds)
        String emptySeriesBody = """
            {
              "name": "Invalid Series",
              "email": "valid@example.org",
              "deliveryFormat": "PDF",
              "active": true,
              "serieIds": []
            }
            """;
        mockMvc.perform(post("/admin-api/distribution-recipients")
                .headers(PingJwtTestSupport.authHeader(adminBearer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(emptySeriesBody))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.code").value("distribution.recipient.series-required"));

        // 4) 404 Not Found
        doThrow(new NotFoundException(DistributionRecipientAdminService.CODE_RECIPIENT_NOT_FOUND))
            .when(recipientAdminService).delete(missingId);

        mockMvc.perform(delete("/admin-api/distribution-recipients/" + missingId)
                .headers(PingJwtTestSupport.authHeader(adminBearer)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.status").value(404))
            .andExpect(jsonPath("$.code").value("distribution.recipient.not-found"));
    }
}
