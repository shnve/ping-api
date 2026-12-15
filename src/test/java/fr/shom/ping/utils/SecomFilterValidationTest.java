package fr.shom.ping.utils;

import fr.shom.ping.exception.BadRequestException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.WKTReader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// PISAC (spec-004 V11-08): pruebas unitarias de validación WKT/EWKT EPSG:4326, antimeridiano y parseo ISO-8601 UTC
class SecomFilterValidationTest {

    @Test
    void acceptsOmittedAndValidWktAndEwktInEpsg4326() {
        assertThat(SecomGeometryValidator.validateAndNormalizeWkt4326(null)).isNull();
        assertThat(SecomGeometryValidator.validateAndNormalizeWkt4326("")).isNull();

        final String laGuairaBox = "POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))";
        final String normalizedPolygon = SecomGeometryValidator.validateAndNormalizeWkt4326(laGuairaBox);
        assertThat(normalizedPolygon).startsWith("POLYGON");

        final String normalizedEwkt = SecomGeometryValidator.validateAndNormalizeWkt4326("srid=4326; " + laGuairaBox);
        assertThat(normalizedEwkt).isEqualTo(normalizedPolygon);

        final String shipRoute = "LINESTRING(-71.5 11.55, -70.8 11.55)";
        assertThat(SecomGeometryValidator.validateAndNormalizeWkt4326(shipRoute)).startsWith("LINESTRING");

        final String pointWkt = "POINT(-66.95 10.62)";
        assertThat(SecomGeometryValidator.validateAndNormalizeWkt4326(pointWkt)).startsWith("POINT");

        final String globalBbox = "POLYGON((-180 -90, 180 -90, 180 90, -180 90, -180 -90))";
        assertThat(SecomGeometryValidator.validateAndNormalizeWkt4326(globalBbox)).startsWith("POLYGON");
    }

    @Test
    void splitsAntimeridianCrossingGeometriesWithoutTouchingVenezuela() throws Exception {
        final String pacificBox = "POLYGON((175 10, -175 10, -175 20, 175 20, 175 10))";
        final String splitWkt = SecomGeometryValidator.validateAndNormalizeWkt4326(pacificBox);
        assertThat(splitWkt).startsWith("MULTIPOLYGON");

        final GeometryFactory gf = new GeometryFactory();
        final Geometry splitGeom = new WKTReader(gf).read(splitWkt);
        final Point venezuelaPoint = gf.createPoint(new Coordinate(-66.95, 10.62));
        final Point pacificEastPoint = gf.createPoint(new Coordinate(178.0, 15.0));
        final Point pacificWestPoint = gf.createPoint(new Coordinate(-178.0, 15.0));

        assertThat(splitGeom.isValid()).isTrue();
        assertThat(splitGeom.intersects(venezuelaPoint)).isFalse();
        assertThat(splitGeom.intersects(pacificEastPoint)).isTrue();
        assertThat(splitGeom.intersects(pacificWestPoint)).isTrue();

        final String pacificRoute = "LINESTRING(175 10, -175 15)";
        final String splitRouteWkt = SecomGeometryValidator.validateAndNormalizeWkt4326(pacificRoute);
        assertThat(splitRouteWkt).startsWith("MULTILINESTRING");
        final Geometry splitRouteGeom = new WKTReader(gf).read(splitRouteWkt);
        assertThat(splitRouteGeom.intersects(venezuelaPoint)).isFalse();
    }

    @Test
    void rejectsMalformedEmptyNon4326OutOfBoundsInvalidAndOversizedWkt() {
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("   "))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POLYGON((INVALID))"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POLYGON EMPTY"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("SRID=3857;POINT(-7450000 1180000)"))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("4326");
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POINT(-7450500 1186000)"))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("bounds");
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POINT(-66.95 95.0)"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POINT Z (-66.95 10.62 5.0)"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326("POINT(-66.95 10.62 5.0)"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
            "GEOMETRYCOLLECTION(POINT(-66.95 10.62), LINESTRING(-67 10, -66 11))"
        )).isInstanceOf(BadRequestException.class);

        // Poligono auto-intersectante (bowtie)
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
            "POLYGON((-67 10, -66 11, -67 11, -66 10, -67 10))"
        )).isInstanceOf(BadRequestException.class)
            .hasMessageContaining("topology");

        // Intento de inyeccion SQL
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
            "POINT(-66.95 10.62)'; DROP TABLE warning;--"
        )).isInstanceOf(BadRequestException.class);

        // Limite de longitud WKT y limite de vertices
        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
            "POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))", 30, 500
        )).isInstanceOf(BadRequestException.class)
            .hasMessageContaining("length");

        assertThatThrownBy(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
            "POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))", 8192, 4
        )).isInstanceOf(BadRequestException.class)
            .hasMessageContaining("vertex");
    }

    @Test
    void wktValidatorIsThreadSafeUnderConcurrentCalls() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                final double lon = -70.0 + (i * 0.05);
                tasks.add(() -> SecomGeometryValidator.validateAndNormalizeWkt4326(
                    "POLYGON((" + lon + " 10.5, " + (lon + 0.1) + " 10.5, " + (lon + 0.1) + " 10.7, " + lon + " 10.7, " + lon + " 10.5))"
                ));
            }
            for (Future<String> future : pool.invokeAll(tasks)) {
                assertThat(future.get()).startsWith("POLYGON");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void parsesBasicAndExtendedIso8601ToUtcAndValidatesRange() {
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", null)).isNull();
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "")).isNull();

        final Instant expected = Instant.parse("2026-12-14T10:15:30Z");
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "20261214T101530Z")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "20261214T101530")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "20261214T061530-0400")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-12-14T10:15:30Z")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-12-14T06:15:30-04:00")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-12-14T10:15:30")).isEqualTo(expected);
        assertThat(SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-12-14T10:15:30.250Z"))
            .isEqualTo(Instant.parse("2026-12-14T10:15:30.250Z"));

        SecomTemporalFilterParser.validateRange(expected, expected);
        SecomTemporalFilterParser.validateRange(expected, expected.plusSeconds(60));

        assertThatThrownBy(() -> SecomTemporalFilterParser.validateRange(expected.plusSeconds(1), expected))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("validFrom");

        assertThatThrownBy(() -> SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-02-30T00:00:00Z"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomTemporalFilterParser.parseIso8601Utc("validFrom", "20260229T120000Z"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomTemporalFilterParser.parseIso8601Utc("validFrom", "2026-12-14"))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> SecomTemporalFilterParser.parseIso8601Utc("validTo", "invalid-date"))
            .isInstanceOf(BadRequestException.class);
    }
}
