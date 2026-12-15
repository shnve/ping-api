package fr.shom.ping.repository;

import fr.shom.ping.model.Warning;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PISAC (spec-004 V11-08): consulta espacial (PostGIS ST_Intersects en EPSG:4326) y temporal (UTC) paginada en 2 pasos
 * para SECOM v1 (/v1/object/summary y /v1/object).
 */
@Repository
@RequiredArgsConstructor
public class SecomWarningSpatialRepository {

    public record SecomFilteredWarningsPage(List<Warning> warnings, int totalItems) {
    }

    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;

    private final WarningRepository warningRepository;

    public SecomFilteredWarningsPage findPublishedWarnings(
        UUID serieId,
        UUID dataReference,
        String normalizedWkt4326,
        Instant validFrom,
        Instant validTo,
        int secomPageRequest,
        int pageSize
    ) {
        final MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("serieId", serieId);

        final StringBuilder where = new StringBuilder();
        where.append("WHERE w.status = 'PUBLISHED'\n");
        where.append("  AND w.serie_id = :serieId\n");

        if (dataReference != null) {
            where.append("  AND w.id = :dataReference\n");
            params.addValue("dataReference", dataReference);
        }
        if (validTo != null) {
            where.append("  AND COALESCE(w.publication_time, w.creation_date) <= :validTo\n");
            params.addValue("validTo", Timestamp.from(validTo));
        }
        if (validFrom != null) {
            where.append("  AND (w.cancellation_date IS NULL OR w.cancellation_date >= :validFrom)\n");
            params.addValue("validFrom", Timestamp.from(validFrom));
        }
        if (normalizedWkt4326 != null) {
            // PISAC: el lado izquierdo se mantiene exactamente como ST_Transform(geom, 4326) para usar el índice funcional GiST
            where.append("  AND (\n")
                .append("      EXISTS (\n")
                .append("          SELECT 1\n")
                .append("          FROM warning_feature_part fp\n")
                .append("          INNER JOIN warning_feature_part_geometry wfpg ON wfpg.feature_part_id = fp.id\n")
                .append("          WHERE fp.warning_id = w.id\n")
                .append("            AND ST_Intersects(ST_Transform(wfpg.geom, 4326), ST_GeomFromText(:wkt4326, 4326))\n")
                .append("      )\n")
                .append("      OR EXISTS (\n")
                .append("          SELECT 1\n")
                .append("          FROM warning_feature_part fp2\n")
                .append("          INNER JOIN warning_feature_part_affected_area wfpaa ON wfpaa.feature_part_id = fp2.id\n")
                .append("          WHERE fp2.warning_id = w.id\n")
                .append("            AND ST_Intersects(ST_Transform(wfpaa.geom, 4326), ST_GeomFromText(:wkt4326, 4326))\n")
                .append("      )\n")
                .append("  )\n");
            params.addValue("wkt4326", normalizedWkt4326);
        }

        final String countSql = "SELECT COUNT(*) FROM warning w\n" + where;
        final Integer totalCount = namedParameterJdbcTemplate.queryForObject(countSql, params, Integer.class);
        final int totalItems = totalCount != null ? totalCount : 0;

        if (totalItems == 0 || secomPageRequest < 1) {
            return new SecomFilteredWarningsPage(List.of(), totalItems);
        }

        final long offsetLong = (long) (secomPageRequest - 1) * pageSize;
        if (offsetLong >= totalItems) {
            return new SecomFilteredWarningsPage(List.of(), totalItems);
        }

        params.addValue("limit", pageSize);
        params.addValue("offset", (int) offsetLong);

        final String pageSql = "SELECT w.id FROM warning w\n"
            + where
            + "ORDER BY w.publication_time DESC, w.id ASC\n"
            + "LIMIT :limit OFFSET :offset";

        final List<UUID> pageIds = namedParameterJdbcTemplate.queryForList(pageSql, params, UUID.class);
        if (pageIds.isEmpty()) {
            return new SecomFilteredWarningsPage(List.of(), totalItems);
        }

        final Map<UUID, Warning> warningsById = warningRepository.findAllById(pageIds).stream()
            .collect(Collectors.toMap(Warning::getId, Function.identity()));

        final List<Warning> orderedWarnings = pageIds.stream()
            .map(warningsById::get)
            .filter(Objects::nonNull)
            .toList();

        return new SecomFilteredWarningsPage(orderedWarnings, totalItems);
    }
}
