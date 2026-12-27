package fr.shom.ping.utils;

import fr.shom.ping.exception.BadRequestException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.CoordinateSequence;
import org.locationtech.jts.geom.CoordinateSequenceFilter;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.io.WKTWriter;
import org.locationtech.jts.operation.valid.IsValidOp;

import static org.locationtech.jts.geom.PrecisionModel.FLOATING;

/**
 * PISAC (spec-004 V11-08): validador y normalizador defensivo de geometrías WKT/EWKT en EPSG:4326 (lon lat)
 * para consultas SECOM v1, con protección anti-DoS y partición de cruce del antimeridiano (±180°) en JTS.
 */
public final class SecomGeometryValidator {

    public static final int DEFAULT_MAX_WKT_LENGTH = 8192;
    public static final int DEFAULT_MAX_WKT_VERTICES = 500;
    public static final int SRID_WGS84 = 4326;

    private static final GeometryFactory GEOMETRY_FACTORY_4326 =
        new GeometryFactory(new PrecisionModel(FLOATING), SRID_WGS84);

    private static final Pattern EWKT_PREFIX_PATTERN =
        Pattern.compile("(?is)^\\s*SRID\\s*=\\s*(-?\\d+)\\s*;\\s*(.+)$");

    private static final Pattern SAFE_WKT_CHARS_PATTERN =
        Pattern.compile("^[A-Za-z0-9.,()+\\-\\s]+$");

    private static final Pattern Z_OR_M_MODIFIER_PATTERN =
        Pattern.compile(
            "(?is)^\\s*(?:POINT|LINESTRING|POLYGON|MULTIPOINT|MULTILINESTRING|MULTIPOLYGON|GEOMETRYCOLLECTION)\\s+(?:Z|M|ZM)\\b.*"
        );

    private SecomGeometryValidator() {
    }

    public static String validateAndNormalizeWkt4326(String rawGeometry) {
        return validateAndNormalizeWkt4326(rawGeometry, DEFAULT_MAX_WKT_LENGTH, DEFAULT_MAX_WKT_VERTICES);
    }

    public static String validateAndNormalizeWkt4326(String rawGeometry, int maxLength, int maxVertices) {
        if (rawGeometry == null || rawGeometry.isEmpty()) {
            return null;
        }
        if (rawGeometry.trim().isEmpty()) {
            throw new BadRequestException("Wrong parameter value: geometry must not be blank.");
        }
        final int effectiveMaxLength = maxLength > 0 ? maxLength : DEFAULT_MAX_WKT_LENGTH;
        final int effectiveMaxVertices = maxVertices > 0 ? maxVertices : DEFAULT_MAX_WKT_VERTICES;

        if (rawGeometry.length() > effectiveMaxLength) {
            throw new BadRequestException(
                "Wrong parameter value: geometry exceeds maximum WKT length (" + effectiveMaxLength + ")."
            );
        }

        final String wktBody = extractAndValidateEwktBody(rawGeometry);

        if (!SAFE_WKT_CHARS_PATTERN.matcher(wktBody).matches()) {
            throw new BadRequestException("Wrong parameter value: geometry contains disallowed characters.");
        }
        if (Z_OR_M_MODIFIER_PATTERN.matcher(wktBody).matches()) {
            throw new BadRequestException(
                "Wrong parameter value: only 2D WKT geometries in EPSG:4326 (lon lat) are supported."
            );
        }

        // Thread-safety (arquitectura.md §4.6): WKTReader y WKTWriter se instancian por llamada
        final WKTReader reader = new WKTReader(GEOMETRY_FACTORY_4326);
        final Geometry parsed;
        try {
            parsed = reader.read(wktBody);
        } catch (ParseException | IllegalArgumentException e) {
            throw new BadRequestException("Wrong parameter value: malformed WKT geometry.");
        }

        if (parsed == null || parsed.isEmpty()) {
            throw new BadRequestException("Wrong parameter value: geometry must not be empty.");
        }
        if (!isSupportedGeometryType(parsed)) {
            throw new BadRequestException(
                "Wrong parameter value: unsupported WKT geometry type " + parsed.getGeometryType() + "."
            );
        }
        if (parsed.getNumPoints() > effectiveMaxVertices) {
            throw new BadRequestException(
                "Wrong parameter value: geometry exceeds maximum vertex count (" + effectiveMaxVertices + ")."
            );
        }

        validateWgs84CoordinatesAnd2d(parsed);

        final Geometry normalized;
        if (crossesAntimeridian(parsed)) {
            normalized = splitAcrossAntimeridian(parsed);
        } else {
            if (!new IsValidOp(parsed).isValid()) {
                throw new BadRequestException("Wrong parameter value: invalid WKT geometry topology.");
            }
            normalized = parsed;
        }

        normalized.setSRID(SRID_WGS84);
        return new WKTWriter(2).write(normalized);
    }

    private static String extractAndValidateEwktBody(String rawGeometry) {
        final Matcher ewktMatcher = EWKT_PREFIX_PATTERN.matcher(rawGeometry);
        if (ewktMatcher.matches()) {
            final int srid;
            try {
                srid = Integer.parseInt(ewktMatcher.group(1));
            } catch (NumberFormatException e) {
                throw new BadRequestException("Wrong parameter value: invalid SRID in EWKT geometry.");
            }
            if (srid != SRID_WGS84) {
                throw new BadRequestException(
                    "Wrong parameter value: unsupported SRID in EWKT (" + srid + "). Only SRID=4326 is supported."
                );
            }
            return ewktMatcher.group(2).trim();
        }
        if (rawGeometry.toUpperCase(Locale.ROOT).contains("SRID")) {
            throw new BadRequestException("Wrong parameter value: malformed EWKT SRID prefix.");
        }
        return rawGeometry.trim();
    }

    private static boolean isSupportedGeometryType(Geometry geometry) {
        if (geometry instanceof LinearRing) {
            return false;
        }
        return geometry instanceof Point
            || geometry instanceof LineString
            || geometry instanceof Polygon
            || geometry instanceof MultiPoint
            || geometry instanceof MultiLineString
            || geometry instanceof MultiPolygon;
    }

    private static void validateWgs84CoordinatesAnd2d(Geometry geometry) {
        for (Coordinate coordinate : geometry.getCoordinates()) {
            if (!Double.isNaN(coordinate.getZ())) {
                throw new BadRequestException(
                    "Wrong parameter value: 3D/Z coordinates are not supported; use 2D EPSG:4326 (lon lat)."
                );
            }
            if (!Double.isFinite(coordinate.x) || !Double.isFinite(coordinate.y)
                || coordinate.x < -180.0 || coordinate.x > 180.0
                || coordinate.y < -90.0 || coordinate.y > 90.0) {
                throw new BadRequestException(
                    "Wrong parameter value: geometry coordinates out of EPSG:4326 bounds [-180..180, -90..90]."
                );
            }
        }
    }

    private static boolean crossesAntimeridian(Geometry geometry) {
        for (int i = 0; i < geometry.getNumGeometries(); i++) {
            final Geometry part = geometry.getGeometryN(i);
            if (part instanceof LineString line) {
                if (sequenceCrossesAntimeridian(line.getCoordinateSequence())) {
                    return true;
                }
            } else if (part instanceof Polygon polygon) {
                if (sequenceCrossesAntimeridian(polygon.getExteriorRing().getCoordinateSequence())) {
                    return true;
                }
                for (int r = 0; r < polygon.getNumInteriorRing(); r++) {
                    if (sequenceCrossesAntimeridian(polygon.getInteriorRingN(r).getCoordinateSequence())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean sequenceCrossesAntimeridian(CoordinateSequence seq) {
        for (int i = 1; i < seq.size(); i++) {
            final double lon1 = seq.getX(i - 1);
            final double lon2 = seq.getX(i);
            final double deltaLon = Math.abs(lon2 - lon1);
            final boolean fullWorldBoundary = Math.abs(lon1) == 180.0 && Math.abs(lon2) == 180.0;
            if (deltaLon > 180.0 && !fullWorldBoundary) {
                return true;
            }
        }
        return false;
    }

    private static Geometry splitAcrossAntimeridian(Geometry parsed) {
        final Geometry shifted = parsed.copy();
        shifted.apply(new LongitudeShiftFilter(true));

        if (!new IsValidOp(shifted).isValid()) {
            throw new BadRequestException("Wrong parameter value: invalid WKT geometry topology across antimeridian.");
        }

        final Geometry eastClip = GEOMETRY_FACTORY_4326.toGeometry(new Envelope(0.0, 180.0, -90.0, 90.0));
        final Geometry westClip = GEOMETRY_FACTORY_4326.toGeometry(new Envelope(180.0, 360.0, -90.0, 90.0));

        final Geometry eastPart = shifted.intersection(eastClip);
        final Geometry westPart = shifted.intersection(westClip);
        westPart.apply(new LongitudeShiftFilter(false));

        final int targetDimension = parsed.getDimension();
        final List<Geometry> pieces = new ArrayList<>();
        collectDimensionPieces(eastPart, targetDimension, pieces);
        collectDimensionPieces(westPart, targetDimension, pieces);

        if (pieces.isEmpty()) {
            throw new BadRequestException("Wrong parameter value: empty geometry after antimeridian normalization.");
        }

        final Geometry combined = GEOMETRY_FACTORY_4326.buildGeometry(pieces);
        if (combined.isEmpty() || !new IsValidOp(combined).isValid()) {
            throw new BadRequestException("Wrong parameter value: invalid geometry after antimeridian normalization.");
        }
        return combined;
    }

    private static void collectDimensionPieces(Geometry source, int targetDimension, List<Geometry> collector) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (int i = 0; i < source.getNumGeometries(); i++) {
            final Geometry item = source.getGeometryN(i);
            if (!item.isEmpty() && item.getDimension() == targetDimension) {
                collector.add(item);
            }
        }
    }

    private static final class LongitudeShiftFilter implements CoordinateSequenceFilter {
        private final boolean shiftNegativeUp;

        private LongitudeShiftFilter(boolean shiftNegativeUp) {
            this.shiftNegativeUp = shiftNegativeUp;
        }

        @Override
        public void filter(CoordinateSequence seq, int i) {
            final double x = seq.getX(i);
            if (shiftNegativeUp) {
                if (x < 0.0) {
                    seq.setOrdinate(i, 0, x + 360.0);
                }
            } else {
                seq.setOrdinate(i, 0, x - 360.0);
            }
        }

        @Override
        public boolean isDone() {
            return false;
        }

        @Override
        public boolean isGeometryChanged() {
            return true;
        }
    }
}
