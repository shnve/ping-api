package fr.shom.ping.controller;

import fr.shom.ping.service.PublicAccountService;
import fr.shom.ping.service.UserService;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-006 H-2 / DA-3 / CA-A5): el @RateLimiter "rateLimiterUserCreateAPI" de POST /api/users debe estar ACTIVO.
// Las autoconfiguraciones de Resilience4j se descubren exactamente como lo hace Spring Boot 3
// (META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports); con resilience4j-spring-boot2 (solo
// spring.factories) no se descubre ninguna y el limite queda inactivo. Se usa la configuracion real de application.yml
// (limitForPeriod=5, limitRefreshPeriod=60s, timeoutDuration=1s): la 6.a peticion debe responder 429 sin cuerpo.
@WebMvcTest(controllers = UserController.class)
@Import(UserCreationRateLimitWebMvcTest.Resilience4jBootAutoConfigurations.class)
class UserCreationRateLimitWebMvcTest extends AbstractPingWebMvcTest {

    private static final String RESILIENCE4J_PREFIX = "io.github.resilience4j.";
    private static final String AOP_AUTO_CONFIGURATION = "org.springframework.boot.autoconfigure.aop.AopAutoConfiguration";

    @MockitoBean
    UserService userService;

    @MockitoBean
    PublicAccountService publicAccountService;

    @Test
    void resilience4jRateLimiterAutoConfigurationIsDiscoverableBySpringBoot3() {
        assertThat(resilience4jAutoConfigurations())
            .as("autoconfiguracion de RateLimiter registrada en AutoConfiguration.imports")
            .anyMatch(name -> name.endsWith(".RateLimiterAutoConfiguration"));
    }

    @Test
    void sixthUserCreationWithinOneMinuteIsRejectedWithClean429() throws Exception {
        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                    .content(InternalPerimeterSecurityWebMvcTest.body("Abcdefgh1!")))
                .andExpect(status().isCreated());
        }

        final MvcResult rejected = mockMvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content(InternalPerimeterSecurityWebMvcTest.body("Abcdefgh1!")))
            .andExpect(status().isTooManyRequests())
            .andExpect(content().string(""))
            .andReturn();

        assertThat(rejected.getResolvedException())
            .isInstanceOf(RequestNotPermitted.class);
    }

    static List<String> resilience4jAutoConfigurations() {
        final ClassLoader classLoader = UserCreationRateLimitWebMvcTest.class.getClassLoader();
        return StreamSupport.stream(ImportCandidates.load(AutoConfiguration.class, classLoader).spliterator(), false)
            .filter(name -> name.startsWith(RESILIENCE4J_PREFIX))
            .toList();
    }

    // Importa (diferido, como Boot) las autoconfiguraciones de Resilience4j descubiertas + AOP para el aspecto @RateLimiter.
    static class Resilience4jBootAutoConfigurations implements DeferredImportSelector {

        @Override
        public String[] selectImports(AnnotationMetadata importingClassMetadata) {
            return Stream.concat(Stream.of(AOP_AUTO_CONFIGURATION), resilience4jAutoConfigurations().stream()).toArray(String[]::new);
        }
    }
}
