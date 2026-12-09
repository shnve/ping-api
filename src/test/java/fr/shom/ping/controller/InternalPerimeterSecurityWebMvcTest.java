package fr.shom.ping.controller;

import fr.shom.ping.exception.ServiceException;
import fr.shom.ping.model.enums.UserTitle;
import fr.shom.ping.service.PublicAccountService;
import fr.shom.ping.service.UserService;
import fr.shom.ping.service.WarningInternalService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.validation.BindingResult;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-002 A.2 / V11-15): /internal/** denegado en la capa de seguridad aunque el controlador este deshabilitado
// (enabled=false, por defecto) y, ademas, aunque se habilite explicitamente (enabled=true); y rechazo 400 de contrasenas con "/".
@WebMvcTest(controllers = {WarningInternalController.class, UserController.class})
@TestPropertySource(properties = "ping.internal-api.enabled=false")
public class InternalPerimeterSecurityWebMvcTest extends AbstractPingWebMvcTest {

    @MockitoBean
    WarningInternalService warningInternalService;

    @MockitoBean
    UserService userService;

    @MockitoBean
    PublicAccountService publicAccountService;

    @Test
    void internalRoutesAreDeniedWithAndWithoutTokenWhenDisabled() throws Exception {
        final String url = "/internal/warnings/telex?serieId=" + UUID.randomUUID();
        mockMvc.perform(get(url)).andExpect(status().isForbidden());
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve")))
            .andExpect(status().isForbidden());
    }

    @Test
    void passwordWithSlashIsRejectedWith400AndValidPasswordIsCreated() throws Exception {
        doAnswer(invocation -> {
            if (invocation.<BindingResult>getArgument(1).hasErrors()) {
                throw new ServiceException("binding");
            }
            return null;
        }).when(userService).create(any(), any());

        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body("Abcdefgh1/")))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(body("Abcdefgh1!")))
            .andExpect(status().isCreated());
    }

    static String body(String password) {
        return "{\"title\":\"" + UserTitle.values()[0].name() + "\",\"firstname\":\"Ana\",\"lastname\":\"Perez\","
            + "\"email\":\"ana@ejemplo.ve\",\"password\":\"" + password + "\",\"mobilePhoneNumber\":\"+584141234567\",\"hasAcceptedTos\":true}";
    }
}

@WebMvcTest(controllers = {WarningInternalController.class})
@TestPropertySource(properties = "ping.internal-api.enabled=true")
class InternalPerimeterEnabledWebMvcTest extends AbstractPingWebMvcTest {

    @MockitoBean
    WarningInternalService warningInternalService;

    @Test
    void internalRoutesRemainDeniedByHttpSecurityEvenWhenControllerIsEnabled() throws Exception {
        final String url = "/internal/warnings/telex?serieId=" + UUID.randomUUID();
        mockMvc.perform(get(url)).andExpect(status().isForbidden());
        mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, PingJwtTestSupport.bearerFunctionalAdmin("admin@shn.gob.ve")))
            .andExpect(status().isForbidden());
    }
}
