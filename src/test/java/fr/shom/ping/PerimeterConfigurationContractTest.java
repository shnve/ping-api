package fr.shom.ping;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import fr.shom.ping.model.QWarning;
import fr.shom.ping.properties.CartographyProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    // =================================================================================================================
    // PISAC (spec-006 §6.3, Etapa 3C): contratos de pinning Docker, lista negra :ro, imagen GDAL y pisos de dependencias.
    // Métodos nuevos y aditivos: los siete anteriores no cambian.
    // =================================================================================================================

    private static final String PROD_COMPOSE = "db/docker-compose.prod.yml";
    private static final String KEYCLOAK_PROD_COMPOSE = "db/docker-compose.keycloak-prod.yml";
    private static final String DEV_COMPOSE = "db/docker-compose.yml";
    private static final String CLAMAV_COMPOSE = "clamav/docker-compose.yml";
    private static final String BLACKLIST_RO_MOUNT =
        "./keycloak-password-blacklist.txt:/opt/keycloak/data/password-blacklists/pisac-blacklist.txt:ro";
    private static final String GDAL_IMAGE =
        "ghcr.io/osgeo/gdal:ubuntu-full-3.8.4@sha256:4826cdfe7c9b3412c40f40a752d3d83e6a1712c3ea49c75639ed1b7dbab5c64a";
    private static final Pattern IMAGE_LINE = Pattern.compile("(?m)^\\s*image:\\s*(\\S+)\\s*$");
    private static final Pattern PINNED_IMAGE = Pattern.compile("^[^\\s:@]+(/[^\\s:@]+)*:[^\\s:@]+@sha256:[0-9a-f]{64}$");
    private static final Pattern PORT_MAPPING = Pattern.compile("(?m)^\\s*-\\s*\"((?:[0-9.]+:)?\\d+:\\d+)\"\\s*$");

    /** Imágenes verificadas en 182/183 (spec-006 §5.2 / §9.2.2) por servicio. */
    private static final Map<String, String> VERIFIED_IMAGES = Map.of(
        "keycloak", "quay.io/keycloak/keycloak:26.8.2@sha256:8671e6d0c04be1cbad611282a4f01180c548af08a2b028686b00245e90c24406",
        "geoserver", "kartoza/geoserver:3.0.2@sha256:cf408abf5acff0deee0f3e583d25482b2f1d3165db759d3621ff0132df7b93ae",
        "gdal", GDAL_IMAGE,
        "zookeeper", "confluentinc/cp-zookeeper:7.3.2@sha256:5971e800825ce61670124ff8c23f99ce42d95f6592bad4e9a9a77063f7a58af2",
        "kafka", "confluentinc/cp-kafka:7.3.2@sha256:724faab73e5a5d18a83f1f015a52dde0dfac32851dec62c5f0006d6125d45b99",
        "libretranslate", "libretranslate/libretranslate:v1.9.6@sha256:1de2d7056bb8ad607a412f4563d9abe324ff632b43b5be9428bcc8e213aebb32");

    private static List<String> imagesOf(String compose) {
        final List<String> images = new ArrayList<>();
        final Matcher matcher = IMAGE_LINE.matcher(compose);
        while (matcher.find()) {
            images.add(matcher.group(1));
        }
        return images;
    }

    private static String withoutYamlComments(String yaml) {
        return yaml.replaceAll("(?m)^\\s*#.*$", "");
    }

    private static String xmlProperty(String pom, String name) {
        final Matcher matcher = Pattern.compile("<" + Pattern.quote(name) + ">([^<]+)</" + Pattern.quote(name) + ">").matcher(pom);
        assertThat(matcher.find()).as("pom.xml declara <%s>", name).isTrue();
        return matcher.group(1).trim();
    }

    private static int compareVersions(String left, String right) {
        final String[] a = left.split("[.-]");
        final String[] b = right.split("[.-]");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            final int x = i < a.length && a[i].matches("\\d+") ? Integer.parseInt(a[i]) : 0;
            final int y = i < b.length && b[i].matches("\\d+") ? Integer.parseInt(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static void assertVersionAtLeast(String pom, String property, String floor) {
        final String version = xmlProperty(pom, property);
        assertThat(compareVersions(version, floor)).as("%s=%s debe ser >= %s", property, version, floor).isGreaterThanOrEqualTo(0);
    }

    @Test
    void dockerComposeImagesArePinnedWithoutLatest() throws IOException {
        for (String path : new String[]{PROD_COMPOSE, KEYCLOAK_PROD_COMPOSE, DEV_COMPOSE, CLAMAV_COMPOSE}) {
            final List<String> images = imagesOf(read(path));
            assertThat(images).as("%s declara imágenes", path).isNotEmpty();
            assertThat(images).as("%s: toda imagen con etiqueta exacta + @sha256", path)
                .allSatisfy(image -> assertThat(image).matches(PINNED_IMAGE));
        }
        // Producción: ninguna referencia a latest (ni siquiera inmovilizada por digest)
        for (String path : new String[]{PROD_COMPOSE, KEYCLOAK_PROD_COMPOSE, CLAMAV_COMPOSE}) {
            assertThat(imagesOf(read(path))).as("%s sin :latest / *-latest", path)
                .noneMatch(image -> image.contains(":latest") || image.contains("-latest"));
        }
        // Desarrollo: latest solo admitido inmovilizado por digest (Mailpit, DA-10)
        assertThat(imagesOf(read(DEV_COMPOSE))).filteredOn(image -> image.contains("latest"))
            .allSatisfy(image -> assertThat(image).startsWith("axllent/mailpit:latest@sha256:"));

        final String dockerfile = read("db/Dockerfile");
        assertThat(dockerfile)
            .contains("FROM postgis/postgis:13-3.1@sha256:ec995cadee05ab51dcee4771c7781336fa49456c24b742ab9eb811f9bab195d6");
        assertThat(read(KEYCLOAK_PROD_COMPOSE))
            .contains("image: postgres:16.16-alpine@sha256:e7642ac3e515e24afb33f63eb6a21f3326e4c0ae6110129f5ef206ee48502c93");
        assertThat(read(CLAMAV_COMPOSE))
            .contains("image: clamav/clamav:stable_base@sha256:ee425afd8686954aa1cb6588d92d38ede7b26323e8a1c16b4a9fa1d05032463a");
    }

    @Test
    void verifiedImageDigestsAreIdenticalInProdAndDev() throws IOException {
        final String prod = read(PROD_COMPOSE);
        final String dev = read(DEV_COMPOSE);
        VERIFIED_IMAGES.forEach((service, image) -> {
            assertThat(prod).as("prod: %s", service).contains("image: " + image);
            assertThat(dev).as("dev: %s", service).contains("image: " + image);
        });
    }

    @Test
    void prodComposeExcludesMailpitAndBindsLoopbackOnly() throws IOException {
        final String prod = read(PROD_COMPOSE);
        assertThat(prod).doesNotContain("mailpit").doesNotContain("8025").doesNotContain("1025");
        for (String path : new String[]{PROD_COMPOSE, KEYCLOAK_PROD_COMPOSE, CLAMAV_COMPOSE}) {
            final Matcher matcher = PORT_MAPPING.matcher(read(path));
            while (matcher.find()) {
                assertThat(matcher.group(1)).as("%s publica solo en loopback", path).startsWith("127.0.0.1:");
            }
        }
        assertThat(read(DEV_COMPOSE)).contains("mailpit");
    }

    @Test
    void keycloakProdMountsBlacklistReadOnlyAndRunsStart() throws IOException {
        final String keycloakProd = read(KEYCLOAK_PROD_COMPOSE);
        assertThat(keycloakProd).contains(BLACKLIST_RO_MOUNT).contains("command: start");
        // El encabezado explica la diferencia con start-dev: se verifica solo la configuración efectiva (sin comentarios)
        assertThat(withoutYamlComments(keycloakProd)).contains("command: start").doesNotContain("start-dev");
        assertThat(read(PROD_COMPOSE)).contains(BLACKLIST_RO_MOUNT);

        final String script = read("db/keycloak-seguridad-sesion.sh");
        assertThat(script)
            .contains("docker inspect -f '{{range .Mounts}}{{println .Destination}}{{end}}' \"$CONTAINER\" | grep -qx \"$BLACKLIST_TARGET\"")
            .contains("BLACKLIST_TARGET=/opt/keycloak/data/password-blacklists/pisac-blacklist.txt")
            .contains("docker cp \"$SCRIPT_DIR/keycloak-password-blacklist.txt\" \"$CONTAINER:$BLACKLIST_TARGET\"");
        // El docker cp de respaldo solo ocurre en la rama else (montaje ausente)
        final int detection = script.indexOf("if docker inspect -f");
        final int elseBranch = script.indexOf("\nelse\n", detection);
        assertThat(detection).isPositive();
        assertThat(elseBranch).isGreaterThan(detection);
        assertThat(script.indexOf("docker cp \"$SCRIPT_DIR")).isGreaterThan(elseBranch);
        assertThat(script.indexOf("docker exec -i -u 0 \"$CONTAINER\" mkdir -p")).isGreaterThan(elseBranch);
        assertLf("db/keycloak-seguridad-sesion.sh");
    }

    @Test
    void gdalDefaultImageIsPinnedEverywhere() throws IOException {
        assertThat(CartographyProperties.DEFAULT_GDAL_DOCKER_IMAGE).isEqualTo(GDAL_IMAGE);
        assertThat(CartographyProperties.builder().build().getDockerImage()).isEqualTo(GDAL_IMAGE);
        assertThat(read("src/main/java/fr/shom/ping/properties/CartographyProperties.java")).doesNotContain("ubuntu-full-latest");
        assertThat(read("src/main/resources/application.yml"))
            .contains("docker-image: ${GDAL_DOCKER_IMAGE:" + GDAL_IMAGE + "}")
            .doesNotContain("ubuntu-full-latest");
        assertThat(read(".env.example")).contains("GDAL_DOCKER_IMAGE=" + GDAL_IMAGE);
        for (String path : new String[]{PROD_COMPOSE, DEV_COMPOSE}) {
            assertThat(read(path)).contains("image: " + GDAL_IMAGE).doesNotContain("ubuntu-full-latest");
        }
    }

    @Test
    void pomDeclaresPatchedDependencyFloors() throws IOException {
        final String pom = read("pom.xml");
        // Los comentarios PISAC citan los artefactos retirados: se verifica solo el XML efectivo
        final String effectivePom = pom.replaceAll("(?s)<!--.*?-->", "");
        final Matcher parent = Pattern.compile("<parent>.*?<version>([^<]+)</version>.*?</parent>", Pattern.DOTALL).matcher(pom);
        assertThat(parent.find()).isTrue();
        assertThat(compareVersions(parent.group(1).trim(), "3.4.13")).as("spring-boot-starter-parent >= 3.4.13").isGreaterThanOrEqualTo(0);
        assertVersionAtLeast(pom, "tika.version", "3.2.2");
        assertVersionAtLeast(pom, "commons-beanutils.version", "1.11.0");
        assertVersionAtLeast(pom, "commons-lang3.version", "3.18.0");
        assertVersionAtLeast(pom, "commons-validator.version", "1.10.0");
        assertVersionAtLeast(pom, "resilience4j.version", "2.3.0");
        // PISAC (spec-006 Etapa 3D): pisos adicionales para cerrar hallazgos CRITICAL/HIGH de Trivy rootfs en BOOT-INF/lib/
        assertVersionAtLeast(pom, "tomcat.version", "10.1.59");
        assertVersionAtLeast(pom, "jackson-bom.version", "2.18.11");
        assertVersionAtLeast(pom, "postgresql.version", "42.7.12");
        assertVersionAtLeast(pom, "snappy-java.version", "1.1.10.9");
        assertVersionAtLeast(pom, "bouncycastle-jdk18on.version", "1.85");
        assertVersionAtLeast(pom, "owasp-html-sanitizer.version", "20260101.1");
        assertVersionAtLeast(pom, "jsoup.version", "1.23.2");
        assertVersionAtLeast(pom, "junrar.version", "7.6.1");
        assertVersionAtLeast(pom, "lz4-java.version", "1.8.1");
        assertVersionAtLeast(pom, "mchange-commons-java.version", "0.6.0");
        final String guavaVersion = xmlProperty(pom, "guava.version");
        assertThat(guavaVersion).as("Guava debe mantenerse en variante -jre").endsWith("-jre").doesNotContain("-android");
        assertVersionAtLeast(pom, "guava.version", "33.7.2");
        assertThat(effectivePom)
            .doesNotContain("tika-parsers-standard-package")
            .doesNotContain("tika-parser-pdf-module")
            .doesNotContain("resilience4j-spring-boot2")
            .contains("<artifactId>resilience4j-spring-boot3</artifactId>")
            .contains("<artifactId>tika-parser-zip-commons</artifactId>")
            .contains("<artifactId>tika-parser-microsoft-module</artifactId>")
            .contains("<artifactId>tika-parser-pkg-module</artifactId>")
            .contains("<artifactId>snappy-java</artifactId>")
            .contains("<artifactId>lz4-java</artifactId>")
            .contains("<artifactId>mchange-commons-java</artifactId>")
            .doesNotContain("<json-smart.version>")
            .doesNotContain("<commons.lang3.version>")
            .doesNotContain("<jackson-dataformat-xml.version>")
            .doesNotContain("<jackson-module-jakarta-xmlbind-annotations.version>");
    }

    @Test
    void pomAlignsBouncyCastleJdk18onAndExcludesQuerydslAptFromRuntime() throws IOException {
        final String effectivePom = read("pom.xml").replaceAll("(?s)<!--.*?-->", "");
        final Matcher depMgmtMatcher = Pattern.compile("<dependencyManagement>(.*?)</dependencyManagement>", Pattern.DOTALL).matcher(effectivePom);
        assertThat(depMgmtMatcher.find()).as("pom.xml declara <dependencyManagement>").isTrue();
        final String depMgmt = depMgmtMatcher.group(1);

        // Los 4 modulos Bouncy Castle jdk18on usados por Tika 3.2.3 comparten la misma propiedad de version (sin tocar bc*-jdk15on de test)
        for (String bcModule : new String[]{"bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on", "bcjmail-jdk18on"}) {
            assertThat(depMgmt).as("dependencyManagement alinea %s", bcModule)
                .containsPattern("<artifactId>" + Pattern.quote(bcModule) + "</artifactId>\\s*<version>\\$\\{bouncycastle-jdk18on\\.version\\}</version>");
        }
        assertThat(effectivePom).doesNotContain("bcprov-jdk15on").doesNotContain("bcpkix-jdk15on");

        // querydsl-apt vive solo en annotationProcessorPaths y ademas se excluye explicitamente en spring-boot-maven-plugin
        final String withoutDepMgmt = effectivePom.replaceFirst("(?s)<dependencyManagement>.*?</dependencyManagement>", "");
        final Matcher depsMatcher = Pattern.compile("<dependencies>(.*?)</dependencies>", Pattern.DOTALL).matcher(withoutDepMgmt);
        assertThat(depsMatcher.find()).isTrue();
        assertThat(depsMatcher.group(1))
            .contains("<artifactId>querydsl-jpa</artifactId>")
            .doesNotContain("<artifactId>querydsl-apt</artifactId>")
            .doesNotContain("<artifactId>querydsl-codegen</artifactId>");
        assertThat(effectivePom)
            .containsPattern("(?s)<annotationProcessorPaths>.*?<artifactId>querydsl-apt</artifactId>.*?</annotationProcessorPaths>")
            .containsPattern("(?s)<artifactId>spring-boot-maven-plugin</artifactId>.*?<excludes>.*?<artifactId>querydsl-apt</artifactId>.*?<artifactId>querydsl-codegen</artifactId>.*?</excludes>");

        // Las clases Q* siguen generadas y compiladas, mientras querydsl-apt y querydsl-codegen no entran al classpath de ejecucion
        assertThat(QWarning.warning).isNotNull();
        assertThatThrownBy(() -> Class.forName("com.querydsl.apt.jpa.JPAAnnotationProcessor"))
            .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> Class.forName("com.querydsl.codegen.Serializer"))
            .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void securityConfigEnablesEagerHeaderWritingAndNginxEnforcesEdgeHeaders() throws IOException {
        final String securityConfig = read("src/main/java/fr/shom/ping/PingApiKeycloakSecurityConfig.java");
        assertThat(securityConfig)
            .contains("setShouldWriteHeadersEagerly(true)")
            .contains("ObjectPostProcessor<HeaderWriterFilter>");

        final String nginx = read("db/servidor/nginx-seguridad.conf");
        assertThat(nginx)
            .contains("add_header X-Content-Type-Options \"nosniff\" always;")
            .contains("add_header X-Frame-Options \"SAMEORIGIN\" always;")
            .contains("add_header Referrer-Policy \"strict-origin-when-cross-origin\" always;")
            .contains("add_header Content-Security-Policy ");
    }

    @Test
    void nginxKeepsPqcHeaderBuffers() throws IOException {
        assertThat(read("db/servidor/nginx-seguridad.conf")).contains("large_client_header_buffers 4 16k;");
    }

    @Test
    void prodComposeFilesUseLf() throws IOException {
        assertLf(PROD_COMPOSE);
        assertLf(KEYCLOAK_PROD_COMPOSE);
        assertThat(read(".gitattributes"))
            .contains("db/docker-compose.prod.yml text eol=lf")
            .contains("db/docker-compose.keycloak-prod.yml text eol=lf");
    }

    @Test
    void ciWorkflowAndCycloneDxPluginArePinnedAndLeastPrivilege() throws IOException {
        final String workflowPath = ".github/workflows/ci.yml";
        assertLf(workflowPath);
        final String ci = read(workflowPath);
        assertThat(ci)
            .contains("permissions:\n  contents: read")
            .contains("- main")
            .contains("- 'release/**'")
            .contains("workflow_dispatch:")
            .contains("fetch-depth: 0")
            .contains("persist-credentials: false")
            .contains("sha256sum -c -")
            .contains("gitleaks git . --verbose --redact --exit-code 1")
            .contains("mvn -B test -Duser.timezone=UTC")
            .contains("mvn -B package -Psbom -DskipTests -Duser.timezone=UTC")
            .contains("target/bom.json")
            .contains("ping-api-sbom-cyclonedx")
            .doesNotContain("192.168.");
        // Todas las acciones externas uses: deben estar fijadas por commit SHA completo de 40 caracteres hex
        final Matcher usesMatcher = Pattern.compile("(?m)^\\s*-?\\s*uses:\\s*([^#\\s]+)").matcher(ci);
        int usesCount = 0;
        while (usesMatcher.find()) {
            usesCount++;
            assertThat(usesMatcher.group(1)).matches("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+@[0-9a-f]{40}$");
        }
        assertThat(usesCount).isGreaterThanOrEqualTo(4);

        final String pom = read("pom.xml");
        assertVersionAtLeast(pom, "cyclonedx-maven-plugin.version", "2.9.1");
        final String effectivePom = pom.replaceAll("(?s)<!--.*?-->", "");
        assertThat(effectivePom)
            .contains("<artifactId>cyclonedx-maven-plugin</artifactId>")
            .contains("<goal>makeAggregateBom</goal>")
            .contains("<outputFormat>json</outputFormat>")
            .contains("<includeTestScope>false</includeTestScope>")
            .contains("<includeProvidedScope>false</includeProvidedScope>");
    }
}
