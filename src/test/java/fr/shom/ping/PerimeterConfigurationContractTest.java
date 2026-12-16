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
            "GEOREGULATIONS_LINK_MAX_REDIRECTS", "PING_API_JPA_SHOW_SQL", "SECOM_MAX_WKT_LENGTH", "SECOM_MAX_WKT_VERTICES",
            "KEYSTORE_S100_CA_ALIAS", "KEYSTORE_S100_SIGNING_ALIAS", "KEYSTORE_S100_SIGNING_ALGORITHM",
            "KEYSTORE_SECOM_CA_ALIAS", "KEYSTORE_SECOM_SIGNING_ALIAS", "KEYSTORE_SECOM_DIGITAL_SIGNATURE_ALGORITHM",
            "KEYSTORE_SECOM_COMPRESSION_FLAG"}) {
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

    @Test
    void s100SignatureAuditMigrationIsAdditiveLfAndRegisteredLastInDbSchemes() throws IOException {
        final String gitattributes = read(".gitattributes");
        assertThat(gitattributes)
            .contains("src/main/resources/db/schemes/db.schemes-shn-*.xml text eol=lf")
            .contains("src/main/resources/db/schemes/db.schemes-shomar-*.xml text eol=lf")
            .contains("src/main/resources/db/schemes/db.schemes.xml text eol=lf");
        assertLf(".gitattributes");

        final String schemesMaster = read("src/main/resources/db/schemes/db.schemes.xml");
        assertLf("src/main/resources/db/schemes/db.schemes.xml");
        assertThat(schemesMaster)
            .contains("<include file=\"classpath:db/schemes/db.schemes-shomar-signature-audit.xml\" />");
        assertThat(schemesMaster.indexOf("db.schemes-shomar-signature-audit.xml"))
            .isGreaterThan(schemesMaster.indexOf("db.schemes-shomar-user-manual-onboarding.xml"));

        final String auditChangeset = read("src/main/resources/db/schemes/db.schemes-shomar-signature-audit.xml");
        assertThat(auditChangeset)
            .contains("id=\"DB.Schemes.SHOMAR.Secom.S100SignatureAuditLog\"")
            .contains("tableName=\"s100_signature_audit_log\"")
            .contains("name=\"batch_id\"")
            .contains("idx_s100_sig_audit_signed_at")
            .contains("idx_s100_sig_audit_warning_id")
            .contains("idx_s100_sig_audit_batch_id");
        assertLf("src/main/resources/db/schemes/db.schemes-shomar-signature-audit.xml");
    }
}
