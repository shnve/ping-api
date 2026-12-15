package fr.shom.ping;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// PISAC (spec-002 CA-01..CA-06): contrato estatico de perimetro, configuracion, systemd, Keycloak y tema ES/EN
class PerimeterConfigurationContractTest {

    private static final String SPECIALS = "! @ # $ % ^ & * ( ) - _ = + . , ?";

    private static String read(String relative) throws IOException {
        return Files.readString(Path.of(relative), StandardCharsets.UTF_8);
    }

    private static void assertLf(String relative) throws IOException {
        assertThat(read(relative)).as("%s debe usar LF", relative).doesNotContain("\r");
    }

    @Test
    void applicationYmlHardensPerimeterAndDefaults() throws IOException {
        final String yml = read("src/main/resources/application.yml");
        assertThat(yml).contains("address: ${SERVER_ADDRESS:127.0.0.1}")
            .contains("enabled: ${PING_INTERNAL_API_ENABLED:false}")
            .contains("statement_timeout=${DB_STATEMENT_TIMEOUT_MS:30000}")
            .contains("connection-timeout: ${DB_CONNECTION_TIMEOUT_MS:10000}")
            .contains("secom-max-wkt-length: ${SECOM_MAX_WKT_LENGTH:8192}")
            .contains("secom-max-wkt-vertices: ${SECOM_MAX_WKT_VERTICES:500}")
            .doesNotContain("- /internal/**")
            .doesNotContain("show-sql: true")
            .doesNotContainPattern("(?i):\\s*(trace|debug)\\s*(\\r?\\n|$)");
    }

    @Test
    void envExampleDocumentsNewVariablesWithLf() throws IOException {
        final String env = read(".env.example");
        for (String key : new String[]{"SERVER_ADDRESS", "PING_INTERNAL_API_ENABLED", "DB_CONNECTION_TIMEOUT_MS",
            "DB_STATEMENT_TIMEOUT_MS", "GEOREGULATIONS_LINK_CONNECT_TIMEOUT_MS", "GEOREGULATIONS_LINK_READ_TIMEOUT_MS",
            "GEOREGULATIONS_LINK_MAX_REDIRECTS", "PING_API_JPA_SHOW_SQL", "SECOM_MAX_WKT_LENGTH", "SECOM_MAX_WKT_VERTICES"}) {
            assertThat(env).contains(key + "=");
        }
        assertLf(".env.example");
        assertThat(env).endsWith("\n");
    }

    @Test
    void systemdUnitRunsAsDedicatedUserInUtc() throws IOException {
        final String unit = read("db/servidor/ping-api.service");
        assertThat(unit).contains("User=pisac").contains("-Duser.timezone=UTC").doesNotContain("User=root1");
        assertLf("db/servidor/ping-api.service");
    }

    @Test
    void keycloakScriptEnforcesWhitelistBlacklistAndMinimalScopes() throws IOException {
        final String script = read("db/keycloak-seguridad-sesion.sh");
        assertThat(script).contains("regexPattern(^[A-Za-z0-9!@#$%^&*\\x28\\x29_=+.,?-]{10,128}$)")
            .contains("passwordBlacklist(pisac-blacklist.txt)")
            .contains("scope-mappings")
            .contains("fullScopeAllowed=false");
        assertLf("db/keycloak-seguridad-sesion.sh");
        assertLf("db/keycloak-password-blacklist.txt");
        assertThat(Files.readAllLines(Path.of("db/keycloak-password-blacklist.txt")))
            .isNotEmpty().allSatisfy(line -> assertThat(line.length()).isGreaterThanOrEqualTo(10));
    }

    @Test
    void keycloakThemeExplainsAllowedSpecialsInBothLanguages() throws IOException {
        for (String lang : new String[]{"es", "en"}) {
            final String path = "db/keycloak-themes/pisac/login/messages/messages_" + lang + ".properties";
            final String messages = read(path);
            assertThat(messages).contains("invalidPasswordRegexPatternMessage=")
                .contains("invalidPasswordMinSpecialCharsMessage=")
                .contains(SPECIALS);
            assertLf(path);
        }
        assertThat(read("db/keycloak-themes/pisac/login/template.ftl")).contains("pisacPasswordRuleSpecials");
        assertLf("db/keycloak-themes/pisac/login/template.ftl");
        assertLf("db/keycloak-themes/pisac/login/resources/css/pisac-login.css");
    }

    @Test
    void secomSpatialMigrationIsAdditiveAndRegisteredLastInDbSchemes() throws IOException {
        final String schemesMaster = read("src/main/resources/db/schemes/db.schemes.xml");
        assertThat(schemesMaster)
            .contains("<include file=\"classpath:db/data/db.data-shomar-rebrand.xml\" />")
            .contains("<include file=\"classpath:db/schemes/db.schemes-shomar-secom-spatial-indexes.xml\" />");
        assertThat(schemesMaster.indexOf("db.schemes-shomar-secom-spatial-indexes.xml"))
            .isGreaterThan(schemesMaster.indexOf("db.data-shomar-rebrand.xml"));

        final String spatialChangeset = read("src/main/resources/db/schemes/db.schemes-shomar-secom-spatial-indexes.xml");
        assertThat(spatialChangeset)
            .contains("id=\"DB.Schemes.SHOMAR.Secom.SpatialAndTemporalIndexes\"")
            .contains("idx_wfpg_geom_4326_gist")
            .contains("idx_wfpaa_geom_4326_gist")
            .contains("USING GIST (ST_Transform(geom, 4326))");
        assertLf("src/main/resources/db/schemes/db.schemes-shomar-secom-spatial-indexes.xml");
    }
}
