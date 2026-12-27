package fr.shom.ping.repository;

import fr.shom.ping.model.Warning;
import fr.shom.ping.repository.SecomWarningSpatialRepository.SecomFilteredWarningsPage;
import fr.shom.ping.utils.SecomGeometryValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.Mockito;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.when;

// PISAC (spec-004 §6.1 Capa 4): integración real contra PostgreSQL/PostGIS local con rollback automático
@EnabledIfSystemProperty(named = "pisac.it.postgis", matches = "true")
class SecomPostgisSpatialIntegrationTest {

    @Test
    void verifiesGistIndexesSpatialIntersectionsAntimeridianTemporalOverlapAndPublicationStatus() throws Exception {
        final Map<String, String> env = loadDotEnvIfPresent();
        final String url = env.getOrDefault("SPRING_DATASOURCE_URL", "jdbc:postgresql://127.0.0.1:5432/ping-api");
        final String user = env.getOrDefault("POSTGRES_USER", "ping-api");
        final String password = env.getOrDefault("POSTGRES_PASSWORD", "ping-api");

        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            conn.setAutoCommit(false);
            try {
                final SingleConnectionDataSource ds = new SingleConnectionDataSource(conn, true);
                final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(ds);

                // 1) Confirmar existencia de los indices funcionales GiST creados por Liquibase
                final List<String> gistIndexes = jdbc.queryForList(
                    "SELECT indexname FROM pg_indexes "
                        + "WHERE indexname IN ('idx_wfpg_geom_4326_gist', 'idx_wfpaa_geom_4326_gist') "
                        + "ORDER BY indexname",
                    new MapSqlParameterSource(),
                    String.class
                );
                assertThat(gistIndexes).containsExactly("idx_wfpaa_geom_4326_gist", "idx_wfpg_geom_4326_gist");

                // 2) Tomar cualquier serie existente en la BD local (o crear una efimera dentro de la transaccion)
                final UUID serieId = resolveOrInsertTestSerie(jdbc);

                final UUID warningLaGuairaId = UUID.randomUUID();
                final UUID warningGolfoId = UUID.randomUUID();
                final UUID warningGeneralNoGeomId = UUID.randomUUID();
                final UUID warningDraftId = UUID.randomUUID();
                final UUID warningPendingId = UUID.randomUUID();

                insertWarning(jdbc, warningLaGuairaId, serieId, 9001, "PUBLISHED",
                    Instant.parse("2026-12-10T00:00:00Z"), Instant.parse("2026-12-20T00:00:00Z"));
                insertPartGeom(jdbc, warningLaGuairaId, true,
                    "POLYGON((-66.96 10.60, -66.92 10.60, -66.92 10.63, -66.96 10.63, -66.96 10.60))");

                insertWarning(jdbc, warningGolfoId, serieId, 9002, "PUBLISHED",
                    Instant.parse("2026-12-12T00:00:00Z"), null);
                insertPartGeom(jdbc, warningGolfoId, false,
                    "POLYGON((-71.30 11.40, -71.00 11.40, -71.00 11.70, -71.30 11.70, -71.30 11.40))");

                insertWarning(jdbc, warningGeneralNoGeomId, serieId, 9003, "PUBLISHED",
                    Instant.parse("2026-12-13T00:00:00Z"), null);

                insertWarning(jdbc, warningDraftId, serieId, 9004, "DRAFT",
                    Instant.parse("2026-12-14T00:00:00Z"), null);
                insertPartGeom(jdbc, warningDraftId, true,
                    "POLYGON((-66.96 10.60, -66.92 10.60, -66.92 10.63, -66.96 10.63, -66.96 10.60))");

                insertWarning(jdbc, warningPendingId, serieId, 9005, "PENDING_APPROVAL",
                    Instant.parse("2026-12-14T00:00:00Z"), null);
                insertPartGeom(jdbc, warningPendingId, true,
                    "POLYGON((-66.96 10.60, -66.92 10.60, -66.92 10.63, -66.96 10.63, -66.96 10.60))");

                final WarningRepository warningRepo = Mockito.mock(WarningRepository.class);
                when(warningRepo.findAllById(anyIterable())).thenAnswer(inv -> {
                    final Iterable<UUID> ids = inv.getArgument(0);
                    final java.util.ArrayList<Warning> list = new java.util.ArrayList<>();
                    for (UUID id : ids) {
                        list.add(Warning.builder().id(id).build());
                    }
                    return list;
                });

                final SecomWarningSpatialRepository spatialRepo = new SecomWarningSpatialRepository(jdbc, warningRepo);

                // A) Sin geometria: incluye los 3 PUBLISHED (incluido general sin geometria), excluye DRAFT y PENDING_APPROVAL
                final SecomFilteredWarningsPage allPublished =
                    spatialRepo.findPublishedWarnings(serieId, null, null, null, null, 1, 40);
                assertThat(allPublished.totalItems()).isGreaterThanOrEqualTo(3);
                final List<UUID> allIds = allPublished.warnings().stream().map(Warning::getId).toList();
                assertThat(allIds).contains(warningGeneralNoGeomId, warningGolfoId, warningLaGuairaId)
                    .doesNotContain(warningDraftId, warningPendingId);
                assertThat(allIds.indexOf(warningGeneralNoGeomId))
                    .isLessThan(allIds.indexOf(warningGolfoId));
                assertThat(allIds.indexOf(warningGolfoId))
                    .isLessThan(allIds.indexOf(warningLaGuairaId));

                // B) Poligono en La Guaira -> solo warningLaGuairaId
                final String laGuairaQuery = SecomGeometryValidator.validateAndNormalizeWkt4326(
                    "POLYGON((-67.00 10.58, -66.90 10.58, -66.90 10.65, -67.00 10.65, -67.00 10.58))"
                );
                final SecomFilteredWarningsPage onlyLaGuaira =
                    spatialRepo.findPublishedWarnings(serieId, null, laGuairaQuery, null, null, 1, 40);
                assertThat(onlyLaGuaira.warnings().stream().map(Warning::getId))
                    .contains(warningLaGuairaId)
                    .doesNotContain(warningGolfoId, warningGeneralNoGeomId, warningDraftId, warningPendingId);

                // C) Poligono en alta mar / Atlantico Norte fuera de avisos -> 0 resultados
                final String remoteOceanQuery = SecomGeometryValidator.validateAndNormalizeWkt4326(
                    "POLYGON((-30.0 30.0, -29.0 30.0, -29.0 31.0, -30.0 31.0, -30.0 30.0))"
                );
                final SecomFilteredWarningsPage emptyOcean =
                    spatialRepo.findPublishedWarnings(serieId, null, remoteOceanQuery, null, null, 1, 40);
                assertThat(emptyOcean.totalItems()).isZero();
                assertThat(emptyOcean.warnings()).isEmpty();

                // D) Derrota LINESTRING cruzando affected_area en Golfo de Venezuela -> warningGolfoId
                final String shipRoute = SecomGeometryValidator.validateAndNormalizeWkt4326(
                    "LINESTRING(-71.50 11.55, -70.80 11.55)"
                );
                final SecomFilteredWarningsPage golfoMatch =
                    spatialRepo.findPublishedWarnings(serieId, null, shipRoute, null, null, 1, 40);
                assertThat(golfoMatch.warnings().stream().map(Warning::getId))
                    .contains(warningGolfoId)
                    .doesNotContain(warningLaGuairaId, warningDraftId, warningPendingId);

                // E) Poligono cruzando el antimeridiano en el Pacifico -> 0 resultados en Venezuela
                final String antimeridianQuery = SecomGeometryValidator.validateAndNormalizeWkt4326(
                    "POLYGON((175 10, -175 10, -175 20, 175 20, 175 10))"
                );
                final SecomFilteredWarningsPage pacificResult =
                    spatialRepo.findPublishedWarnings(serieId, null, antimeridianQuery, null, null, 1, 40);
                assertThat(pacificResult.totalItems()).isZero();

                // F) Filtro temporal UTC combinado con La Guaira fuera y dentro de [2026-12-10, 2026-12-20]
                final SecomFilteredWarningsPage afterCancel = spatialRepo.findPublishedWarnings(
                    serieId, null, laGuairaQuery, Instant.parse("2026-12-21T00:00:00Z"), null, 1, 40
                );
                assertThat(afterCancel.warnings().stream().map(Warning::getId)).doesNotContain(warningLaGuairaId);

                final SecomFilteredWarningsPage insideWindow = spatialRepo.findPublishedWarnings(
                    serieId, null, laGuairaQuery,
                    Instant.parse("2026-12-15T00:00:00Z"), Instant.parse("2026-12-16T00:00:00Z"), 1, 40
                );
                assertThat(insideWindow.warnings().stream().map(Warning::getId)).contains(warningLaGuairaId);
            } finally {
                conn.rollback();
            }
        }
    }

    private static UUID resolveOrInsertTestSerie(NamedParameterJdbcTemplate jdbc) {
        final UUID serieId = UUID.randomUUID();
        jdbc.update(
            "INSERT INTO serie (id, name, type, s124_identifier) "
                + "VALUES (:id, 'SERIE TEST SECOM POSTGIS', 'COASTAL_NAVIGATIONAL_WARNING', 'T')",
            new MapSqlParameterSource("id", serieId)
        );
        return serieId;
    }

    private static void insertWarning(
        NamedParameterJdbcTemplate jdbc,
        UUID warningId,
        UUID serieId,
        int warningNumber,
        String status,
        Instant publicationTime,
        Instant cancellationDate
    ) {
        final MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("id", warningId)
            .addValue("serieId", serieId)
            .addValue("num", warningNumber)
            .addValue("status", status)
            .addValue("created", Timestamp.from(publicationTime))
            .addValue("pub", Timestamp.from(publicationTime))
            .addValue("cancel", cancellationDate != null ? Timestamp.from(cancellationDate) : null);
        jdbc.update(
            "INSERT INTO warning (id, serie_id, name_of_series, production_agency, warning_number, year, status, "
                + "warning_hazard_type_general, creation_date, publication_time, cancellation_date, "
                + "add_cancellation_time_to_telex, is_bathy, cancellation_requested) "
                + "VALUES (:id, :serieId, 'SERIE TEST SECOM POSTGIS', 'SHOMAR', :num, 2026, :status, "
                + "'AIDS_TO_NAVIGATION', :created, :pub, :cancel, true, false, false)",
            params
        );
    }

    private static void insertPartGeom(
        NamedParameterJdbcTemplate jdbc,
        UUID warningId,
        boolean primaryGeometry,
        String wkt4326
    ) {
        final UUID partId = UUID.randomUUID();
        jdbc.update(
            "INSERT INTO warning_feature_part (id, warning_id, position) VALUES (:id, :wId, 1)",
            new MapSqlParameterSource().addValue("id", partId).addValue("wId", warningId)
        );
        final String table = primaryGeometry ? "warning_feature_part_geometry" : "warning_feature_part_affected_area";
        jdbc.update(
            "INSERT INTO " + table + " (feature_part_id, geom) "
                + "VALUES (:pId, ST_Transform(ST_GeomFromText(:wkt, 4326), 3857))",
            new MapSqlParameterSource().addValue("pId", partId).addValue("wkt", wkt4326)
        );
    }

    private static Map<String, String> loadDotEnvIfPresent() throws IOException {
        final Map<String, String> map = new HashMap<>();
        final Path envPath = Path.of(".env");
        if (Files.isRegularFile(envPath)) {
            for (String line : Files.readAllLines(envPath, StandardCharsets.UTF_8)) {
                final String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#") && trimmed.contains("=")) {
                    final int idx = trimmed.indexOf('=');
                    map.put(trimmed.substring(0, idx).trim(), trimmed.substring(idx + 1).trim());
                }
            }
        }
        return map;
    }
}
