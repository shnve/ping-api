package fr.shom.ping.utils;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// PISAC: motor determinista de seleccion de banda unica, escala impresa optima, encaje a bordes de carta
// y medicion de margen transparente (collar COG), alineado 1:1 con NauticalCartographyService de ping-web.
public final class PdfCartographyFrameResolver {

    public static final double EARTH_RADIUS_M = 6378137.0;
    public static final double PDF_GEOMETRY_EXTENT_MULTIPLIER = 1.25;
    public static final double MIN_GEOMETRY_FIT_MULTIPLIER = 1.08;
    public static final double MIN_PDF_FRAME_WIDTH_3857 = 450.0;
    public static final double MIN_GEOMETRY_COVERAGE_RATIO = 0.80;
    public static final double MIN_FRAME_COVERAGE_RATIO = 0.85;
    public static final int COVERAGE_GRID_STEPS = 11;
    public static final double PDF_MAX_EMPTY_RATIO = 0.03;

    private static final int EMPTY_PIXEL_ALPHA = 10;
    private static final int EMPTY_SAMPLE_STEP_PX = 4;

    public record PdfBandFrame(Integer band, double[] bbox3857) {
    }

    private record PartialCandidate(int band, double[] bbox3857, double geomCov, double frameCov) {
    }

    private PdfCartographyFrameResolver() {
    }

    public static double getOptimalScaleForBand(int band) {
        if (band >= 6) {
            return 5000.0;
        }
        return switch (band) {
            case 5 -> 18000.0;
            case 4 -> 55000.0;
            case 3 -> 180000.0;
            default -> 600000.0;
        };
    }

    public static PdfBandFrame resolveSingleBandPdfFrame(
        double[] rawExtent3857,
        int widthPx,
        int heightPx,
        int dpi,
        List<Number[]> extents,
        int maxBand
    ) {
        final double minX = rawExtent3857[0];
        final double minY = rawExtent3857[1];
        final double maxX = rawExtent3857[2];
        final double maxY = rawExtent3857[3];

        final double[] swLonLat = toWgs84LonLat(minX, minY);
        final double[] neLonLat = toWgs84LonLat(maxX, maxY);
        final double centerLat = (swLonLat[1] + neLonLat[1]) / 2.0;
        final double cosLat = Math.max(0.2, Math.cos(Math.toRadians(centerLat)));
        final double aspect = (double) widthPx / heightPx;
        final double logicalPaperWidthM = widthPx * (0.0254 / dpi);

        if (extents == null || extents.isEmpty()) {
            final double[] fallbackBbox = fitAndClampBboxToEnvelope(
                rawExtent3857,
                nominalWidthForBand(2, logicalPaperWidthM, cosLat),
                aspect,
                null
            );
            return new PdfBandFrame(null, fallbackBbox);
        }

        final Map<Integer, List<double[]>> granulesByBand = new HashMap<>();
        for (Number[] row : extents) {
            if (row == null || row.length < 5) {
                continue;
            }
            if (row[0] == null || row[1] == null || row[2] == null || row[3] == null || row[4] == null) {
                continue;
            }
            final int band = Math.min(6, Math.max(2, (int) Math.round(row[0].doubleValue())));
            final double[] eSw = toMercator3857(row[1].doubleValue(), row[2].doubleValue());
            final double[] eNe = toMercator3857(row[3].doubleValue(), row[4].doubleValue());
            if (!Double.isFinite(eSw[0]) || !Double.isFinite(eSw[1])
                || !Double.isFinite(eNe[0]) || !Double.isFinite(eNe[1])
                || eSw[0] >= eNe[0] || eSw[1] >= eNe[1]) {
                continue;
            }
            granulesByBand.computeIfAbsent(band, k -> new ArrayList<>())
                .add(new double[]{eSw[0], eSw[1], eNe[0], eNe[1]});
        }

        PartialCandidate bestPartial = null;
        for (int band = Math.min(6, maxBand); band >= 2; band--) {
            final List<double[]> allBandGranules = granulesByBand.get(band);
            if (allBandGranules == null || allBandGranules.isEmpty()) {
                continue;
            }
            final List<double[]> intersecting = new ArrayList<>();
            for (double[] g : allBandGranules) {
                if (minX <= g[2] && maxX >= g[0] && minY <= g[3] && maxY >= g[1]) {
                    intersecting.add(g);
                }
            }
            if (intersecting.isEmpty()) {
                continue;
            }

            final double geomCov = computeCoverageRatio(rawExtent3857, allBandGranules);
            final double[] targetEnvelope = selectBestChartEnvelope(rawExtent3857, intersecting);
            final double[] candidateBbox = fitAndClampBboxToEnvelope(
                rawExtent3857,
                nominalWidthForBand(band, logicalPaperWidthM, cosLat),
                aspect,
                targetEnvelope
            );
            final double frameCov = computeCoverageRatio(candidateBbox, allBandGranules);

            if (geomCov >= MIN_GEOMETRY_COVERAGE_RATIO && frameCov >= MIN_FRAME_COVERAGE_RATIO) {
                return new PdfBandFrame(band, candidateBbox);
            }

            if (bestPartial == null
                || (geomCov >= MIN_GEOMETRY_COVERAGE_RATIO && bestPartial.geomCov() < MIN_GEOMETRY_COVERAGE_RATIO)
                || (geomCov >= MIN_GEOMETRY_COVERAGE_RATIO
                    && bestPartial.geomCov() >= MIN_GEOMETRY_COVERAGE_RATIO
                    && frameCov > bestPartial.frameCov() + 0.05)
                || (geomCov < MIN_GEOMETRY_COVERAGE_RATIO
                    && bestPartial.geomCov() < MIN_GEOMETRY_COVERAGE_RATIO
                    && geomCov > bestPartial.geomCov() + 0.05)) {
                bestPartial = new PartialCandidate(band, candidateBbox, geomCov, frameCov);
            }
        }

        if (bestPartial != null) {
            return new PdfBandFrame(bestPartial.band(), bestPartial.bbox3857());
        }

        final List<double[]> b2Granules = (maxBand >= 2) ? granulesByBand.get(2) : null;
        if (b2Granules != null && !b2Granules.isEmpty()) {
            final double[] b2Envelope = unionEnvelopes(b2Granules);
            return new PdfBandFrame(
                2,
                fitAndClampBboxToEnvelope(
                    rawExtent3857,
                    nominalWidthForBand(2, logicalPaperWidthM, cosLat),
                    aspect,
                    b2Envelope
                )
            );
        }

        return new PdfBandFrame(
            null,
            fitAndClampBboxToEnvelope(
                rawExtent3857,
                nominalWidthForBand(2, logicalPaperWidthM, cosLat),
                aspect,
                null
            )
        );
    }

    public static double measureEmptyRatio(BufferedImage image) {
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return 1.0;
        }
        final int widthPx = image.getWidth();
        final int heightPx = image.getHeight();
        int empty = 0;
        int total = 0;
        for (int y = 0; y < heightPx; y += EMPTY_SAMPLE_STEP_PX) {
            for (int x = 0; x < widthPx; x += EMPTY_SAMPLE_STEP_PX) {
                total++;
                final int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha < EMPTY_PIXEL_ALPHA) {
                    empty++;
                }
            }
        }
        return total > 0 ? (double) empty / total : 0.0;
    }

    public static double[] toWgs84LonLat(double x, double y) {
        if (Math.abs(x) <= 180.0 && Math.abs(y) <= 90.0) {
            return new double[]{x, y};
        }
        final double lon = Math.toDegrees(x / EARTH_RADIUS_M);
        final double lat = Math.toDegrees(2.0 * Math.atan(Math.exp(y / EARTH_RADIUS_M)) - (Math.PI / 2.0));
        return new double[]{lon, lat};
    }

    public static double[] toMercator3857(double x, double y) {
        if (Math.abs(x) > 180.0 || Math.abs(y) > 90.0) {
            return new double[]{x, y};
        }
        final double clampedLat = Math.max(-85.05112878, Math.min(85.05112878, y));
        final double mx = Math.toRadians(x) * EARTH_RADIUS_M;
        final double my = Math.log(Math.tan((Math.PI / 4.0) + (Math.toRadians(clampedLat) / 2.0))) * EARTH_RADIUS_M;
        return new double[]{mx, my};
    }

    private static double nominalWidthForBand(int band, double logicalPaperWidthM, double cosLat) {
        return (logicalPaperWidthM * getOptimalScaleForBand(band)) / cosLat;
    }

    private static double[] selectBestChartEnvelope(double[] geomExtent, List<double[]> intersectingGranules) {
        if (intersectingGranules.size() == 1) {
            return intersectingGranules.get(0);
        }
        final double gMinX = geomExtent[0];
        final double gMinY = geomExtent[1];
        final double gMaxX = geomExtent[2];
        final double gMaxY = geomExtent[3];

        double[] bestSingle = null;
        double bestClearance = Double.NEGATIVE_INFINITY;
        for (double[] gran : intersectingGranules) {
            if (computeCoverageRatio(geomExtent, List.of(gran)) >= 0.95) {
                final double clearanceX = Math.min(gMinX - gran[0], gran[2] - gMaxX);
                final double clearanceY = Math.min(gMinY - gran[1], gran[3] - gMaxY);
                final double clearance = Math.min(clearanceX, clearanceY);
                if (clearance > bestClearance) {
                    bestClearance = clearance;
                    bestSingle = gran;
                }
            }
        }
        return bestSingle != null ? bestSingle : unionEnvelopes(intersectingGranules);
    }

    private static double[] unionEnvelopes(List<double[]> envelopes) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (double[] e : envelopes) {
            if (e[0] < minX) {
                minX = e[0];
            }
            if (e[1] < minY) {
                minY = e[1];
            }
            if (e[2] > maxX) {
                maxX = e[2];
            }
            if (e[3] > maxY) {
                maxY = e[3];
            }
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    private static double computeCoverageRatio(double[] targetBox, List<double[]> granules) {
        final double minX = targetBox[0];
        final double minY = targetBox[1];
        final double maxX = targetBox[2];
        final double maxY = targetBox[3];
        final double spanX = Math.max(0.0, maxX - minX);
        final double spanY = Math.max(0.0, maxY - minY);
        final int steps = COVERAGE_GRID_STEPS;
        int covered = 0;
        final int total = steps * steps;

        for (int i = 0; i < steps; i++) {
            final double x = spanX == 0.0 ? minX : minX + (spanX * i) / (steps - 1);
            for (int j = 0; j < steps; j++) {
                final double y = spanY == 0.0 ? minY : minY + (spanY * j) / (steps - 1);
                for (double[] g : granules) {
                    if (x >= g[0] && x <= g[2] && y >= g[1] && y <= g[3]) {
                        covered++;
                        break;
                    }
                }
            }
        }
        return (double) covered / total;
    }

    private static double[] fitAndClampBboxToEnvelope(
        double[] rawExtent3857,
        double nominalWidth3857,
        double aspect,
        double[] envelope
    ) {
        final double gMinX = rawExtent3857[0];
        final double gMinY = rawExtent3857[1];
        final double gMaxX = rawExtent3857[2];
        final double gMaxY = rawExtent3857[3];
        final double cx = (gMinX + gMaxX) / 2.0;
        final double cy = (gMinY + gMaxY) / 2.0;
        final double rawW = Math.max(0.0, gMaxX - gMinX);
        final double rawH = Math.max(0.0, gMaxY - gMinY);

        final double prefGeomW = Math.max(
            rawW * PDF_GEOMETRY_EXTENT_MULTIPLIER,
            rawH * PDF_GEOMETRY_EXTENT_MULTIPLIER * aspect
        );
        final double minTightGeomW = Math.max(
            Math.max(rawW * MIN_GEOMETRY_FIT_MULTIPLIER, rawH * MIN_GEOMETRY_FIT_MULTIPLIER * aspect),
            MIN_PDF_FRAME_WIDTH_3857
        );

        double targetWidth = Math.max(prefGeomW, nominalWidth3857);
        if (envelope != null) {
            final double cWidth = Math.max(0.0, envelope[2] - envelope[0]);
            final double cHeight = Math.max(0.0, envelope[3] - envelope[1]);
            final double maxChartFitW = Math.min(cWidth, cHeight * aspect);
            if (targetWidth > maxChartFitW && maxChartFitW >= minTightGeomW) {
                targetWidth = maxChartFitW;
            }
        }

        final double targetHeight = targetWidth / aspect;
        double outMinX = cx - targetWidth / 2.0;
        double outMinY = cy - targetHeight / 2.0;

        if (envelope != null) {
            final double cMinX = envelope[0];
            final double cMinY = envelope[1];
            final double cMaxX = envelope[2];
            final double cMaxY = envelope[3];
            final double cWidth = cMaxX - cMinX;
            final double cHeight = cMaxY - cMinY;

            if (targetWidth <= cWidth) {
                outMinX = Math.max(cMinX, Math.min(outMinX, cMaxX - targetWidth));
            } else {
                outMinX = (cMinX + cMaxX - targetWidth) / 2.0;
            }

            if (targetHeight <= cHeight) {
                outMinY = Math.max(cMinY, Math.min(outMinY, cMaxY - targetHeight));
            } else {
                outMinY = (cMinY + cMaxY - targetHeight) / 2.0;
            }

            final double safePadX = Math.min(targetWidth * 0.045, Math.max(0.0, (targetWidth - rawW) / 2.0));
            final double safePadY = Math.min(targetHeight * 0.06, Math.max(0.0, (targetHeight - rawH) / 2.0));
            outMinX = Math.max(gMaxX + safePadX - targetWidth, Math.min(outMinX, gMinX - safePadX));
            outMinY = Math.max(gMaxY + safePadY - targetHeight, Math.min(outMinY, gMinY - safePadY));
        }

        return new double[]{
            outMinX,
            outMinY,
            outMinX + targetWidth,
            outMinY + targetHeight
        };
    }
}
