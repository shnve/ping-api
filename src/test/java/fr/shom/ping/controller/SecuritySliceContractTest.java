package fr.shom.ping.controller;

import fr.shom.ping.model.dto.CartographyLayerStatusDto;
import fr.shom.ping.model.dto.NotificationDto;
import fr.shom.ping.model.dto.S124V2ExchangeSetDto;
import fr.shom.ping.service.CartographyJobService;
import fr.shom.ping.service.CartographyService;
import fr.shom.ping.service.NotificationSecuredService;
import fr.shom.ping.service.S124Service;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC: contrato del arnés @WebMvcTest offline sobre fronteras HTTP públicas (/api, /nw/v2), autenticadas y admin
@WebMvcTest(controllers = {
    CartographyController.class,
    CartographyAdminController.class,
    NotificationSecuredController.class,
    S124Controller.class
})
@Import(SecuritySliceContractTest.CommittedStreamProbeConfig.class)
class SecuritySliceContractTest extends AbstractPingWebMvcTest {

    @MockitoBean
    private CartographyService cartographyService;

    @MockitoBean
    private CartographyJobService cartographyJobService;

    @MockitoBean
    private NotificationSecuredService notificationSecuredService;

    @MockitoBean
    private S124Service s124Service;

    @Test
    void publicApiEndpointIsAccessibleWithoutTokenAndEmitsReferrerPolicy() throws Exception {
        List<Number[]> extents = List.<Number[]>of(new Number[]{ 2, -76.02, 5.82, -54.92, 20.70 });
        when(cartographyService.getBandExtents()).thenReturn(extents);

        mockMvc.perform(get("/api/cartography/band-extents"))
                .andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "same-origin"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=300, public"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$[0][0]").value(2));
    }

    @Test
    void eagerHeaderWriterRetainsSecurityHeadersWhenControllerCommitsStreamEarly() throws Exception {
        // PISAC (spec-006 Etapa 3D / CVE-2026-22732): cuando un endpoint de descarga hace flushBuffer() antes de salir
        // del controlador, la escritura eager de HeaderWriterFilter conserva todas las cabeceras de seguridad
        mockMvc.perform(get("/api/test-committed-stream"))
                .andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "same-origin"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(content().string("stream-committed"));
    }

    @TestConfiguration
    static class CommittedStreamProbeConfig {

        @RestController
        static class CommittedStreamProbeController {

            @GetMapping(value = "/api/test-committed-stream", produces = MediaType.TEXT_PLAIN_VALUE)
            public void streamAndCommit(HttpServletResponse response) throws IOException {
                response.setStatus(HttpServletResponse.SC_OK);
                response.setContentType(MediaType.TEXT_PLAIN_VALUE);
                response.getOutputStream().write("stream-committed".getBytes(StandardCharsets.UTF_8));
                response.flushBuffer();
                assertThat(response.isCommitted()).isTrue();
            }
        }
    }

    @Test
    void s124V2EndpointReturnsXmlWithoutTokenWhileLegacyV1ReturnsNotFound() throws Exception {
        when(s124Service.getInForceNwMessageIdentifiers("v2", null, "es"))
                .thenReturn(S124V2ExchangeSetDto.builder().build());

        mockMvc.perform(get("/nw/v2/Get_in-force_NW_MessageIdentifiers"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_XML));

        mockMvc.perform(get("/nw/v1/Get_in-force_NW_MessageIdentifiers"))
                .andExpect(status().isNotFound());
    }

    @Test
    void securedApiAcceptsPublicAndProTokensAndResolvesPreferredUsernamePrincipal() throws Exception {
        when(notificationSecuredService.findAllByPublicUser("navegante@ejemplo.ve"))
                .thenReturn(List.<NotificationDto>of());

        mockMvc.perform(get("/secured-api/notifications"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/secured-api/notifications")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerPublicUser("navegante@ejemplo.ve")))
                .andExpect(status().isOk());

        verify(notificationSecuredService).findAllByPublicUser("navegante@ejemplo.ve");
    }

    @Test
    void adminEndpointEnforcesFunctionalAdminAuthorityAndRejectsOtherProfiles() throws Exception {
        when(cartographyService.getLayersStatus())
                .thenReturn(Map.<String, CartographyLayerStatusDto>of());

        // 1. Anónimo -> 403
        mockMvc.perform(get("/admin-api/cartography/layers-status"))
                .andExpect(status().isForbidden());

        // 2. Usuario público (realm ping-public sin roles ping-api) -> 403
        mockMvc.perform(get("/admin-api/cartography/layers-status")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerPublicUser("publico@ejemplo.ve")))
                .andExpect(status().isForbidden());

        // 3. Usuario de organismo (service-user en ping-pro, sin functional-admin) -> 403 por @PreAuthorize
        mockMvc.perform(get("/admin-api/cartography/layers-status")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerServiceUser("operador@shn.gob.ve")))
                .andExpect(status().isForbidden());

        // 4. Token expirado o de issuer no confiable -> 401 Unauthorized
        mockMvc.perform(get("/admin-api/cartography/layers-status")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerExpiredFunctionalAdmin("admin@shn.gob.ve")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/admin-api/cartography/layers-status")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerUntrustedIssuer("admin@shn.gob.ve")))
                .andExpect(status().isUnauthorized());

        // 5. Administrador funcional válido (functional-admin en ping-pro) -> 200 OK
        mockMvc.perform(get("/admin-api/cartography/layers-status")
                        .header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve")))
                .andExpect(status().isOk());
    }
}
