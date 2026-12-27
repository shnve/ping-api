package fr.shom.ping.controller;

import fr.shom.ping.ExtendedErrorAttributes;
import fr.shom.ping.JacksonConfig;
import fr.shom.ping.PingApiExceptionHandler;
import fr.shom.ping.PingApiKeycloakSecurityConfig;
import fr.shom.ping.PingApiKeycloakSecurityConfig.IssuerJwtDecoderFactory;
import fr.shom.ping.PingApiMethodSecurityConfig;
import fr.shom.ping.properties.ProxyProperties;
import fr.shom.ping.repository.ServiceUserRepository;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

// PISAC: clase base reutilizable para pruebas de slice @WebMvcTest con la cadena real OAuth2/MethodSecurity offline
@Import({
    AbstractPingWebMvcTest.OfflineJwtTestConfig.class,
    PingApiKeycloakSecurityConfig.class,
    PingApiMethodSecurityConfig.class,
    ProxyProperties.class,
    PingApiExceptionHandler.class,
    ExtendedErrorAttributes.class,
    JacksonConfig.class
})
@TestPropertySource(properties = {
    "ping.services-url=http://localhost:8180",
    "ping.portal-url=http://localhost:4200",
    "ping.proxy.use-proxy=false"
})
public abstract class AbstractPingWebMvcTest {

    @Autowired
    protected MockMvc mockMvc;

    // Satisface @EnableSchedulerLock declarado en PingApiApplication sin requerir DataSource
    @MockitoBean
    protected LockProvider lockProvider;

    // Satisface PingApiMethodSecurityConfig y permite verificar expresiones hasPermission(...)
    @MockitoBean
    protected ServiceUserRepository serviceUserRepository;

    @TestConfiguration
    static class OfflineJwtTestConfig {

        @Bean
        @Primary
        IssuerJwtDecoderFactory offlineIssuerJwtDecoderFactory() {
            return PingJwtTestSupport::createOfflineDecoder;
        }
    }
}
