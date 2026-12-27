package fr.shom.ping.service;

import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.io.image.ImageData;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.canvas.draw.SolidLine;
import com.itextpdf.layout.Canvas;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.AreaBreak;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Div;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.element.LineSeparator;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.element.Text;
import com.itextpdf.layout.properties.AreaBreakType;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;
import fr.shom.ping.PingApiTranslationsRegistry;
import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.FixedDateRange;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.WarningLocalityNames;
import fr.shom.ping.model.WarningReference;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningReferenceCategoryEnum;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.properties.CartographyProperties;
import fr.shom.ping.service.BulletinService.BulletinDatasetSnapshot;
import fr.shom.ping.service.BulletinService.UtcPeriodRange;
import fr.shom.ping.utils.PdfCartographyFrameResolver;
import fr.shom.ping.utils.PdfCartographyFrameResolver.PdfBandFrame;
import fr.shom.ping.utils.WarningUtil;
import java.awt.BasicStroke;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Service;

// PISAC: generador bilingue (ES/EN) de Boletines Mensuales y Anuales con portada sin QR, mapas a 1/4 y cache autoinvalidado
@Service
@RequiredArgsConstructor
@Slf4j
public class BulletinPdfService {

    public static final int QUARTER_MAP_WIDTH_PX = 460;
    public static final int QUARTER_MAP_HEIGHT_PX = 300;
    public static final float QUARTER_MAP_PRINT_WIDTH_PT = 192f;
    public static final int MAX_CARDS_PER_PAGE = 3;
    public static final int WMS_DPI = 181;

    static final String LAYOUT_VERSION = "v2";

    private static final int WMS_CONNECT_TIMEOUT_MS = 1500;
    private static final int WMS_READ_TIMEOUT_MS = 2500;
    private static final double FALLBACK_GROUP_EMPTY_THRESHOLD = 0.85;
    private static final int MAX_CONCURRENT_PDF_RENDERS = 2;
    private static final long RENDER_SEMAPHORE_TIMEOUT_SECONDS = 30L;
    private static final int MAX_CACHED_PDF_FILES = 32;

    private static final java.awt.Color WATER_BG_AWT = new java.awt.Color(227, 244, 250);
    private static final DeviceRgb NAVY = new DeviceRgb(0, 43, 92);
    private static final DeviceRgb ACCENT_GOLD = new DeviceRgb(180, 83, 9);
    private static final DeviceRgb MUTED = new DeviceRgb(71, 85, 105);
    private static final DeviceRgb SOFT_BG = new DeviceRgb(248, 250, 252);
    private static final DeviceRgb SOFT_BORDER = new DeviceRgb(203, 213, 225);
    private static final DeviceRgb CARD_BORDER = new DeviceRgb(226, 232, 240);
    private static final DeviceRgb CANCELLED_BG = new DeviceRgb(254, 242, 242);
    private static final DeviceRgb CANCELLED_COLOR = new DeviceRgb(185, 28, 28);
    private static final DeviceRgb IN_FORCE_BG = new DeviceRgb(240, 253, 244);
    private static final DeviceRgb IN_FORCE_COLOR = new DeviceRgb(21, 128, 61);

    private static final String[] MONTHS_ES = {
        "ENERO", "FEBRERO", "MARZO", "ABRIL", "MAYO", "JUNIO",
        "JULIO", "AGOSTO", "SEPTIEMBRE", "OCTUBRE", "NOVIEMBRE", "DICIEMBRE"
    };

    private static final String[] MONTHS_EN = {
        "JANUARY", "FEBRUARY", "MARCH", "APRIL", "MAY", "JUNE",
        "JULY", "AUGUST", "SEPTEMBER", "OCTOBER", "NOVEMBER", "DECEMBER"
    };

    private static final DateTimeFormatter UTC_DATETIME_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_GENERATED_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT);

    private record ResolvedWmsCanvas(BufferedImage image, double[] bbox3857) {
    }

    public record RenderedBulletinFile(Path pdfPath, String downloadFilename) {
    }

    private final BulletinService bulletinService;
    private final PingApiTranslationsRegistry translationsRegistry;
    private final CartographyProperties cartographyProperties;
    private final CartographyService cartographyService;

    private final Semaphore renderSemaphore = new Semaphore(MAX_CONCURRENT_PDF_RENDERS);
    private Path customCacheDirectory = null;
    private boolean wmsFetchEnabled = true;

    void setWmsFetchEnabled(boolean wmsFetchEnabled) {
        this.wmsFetchEnabled = wmsFetchEnabled;
    }

    void setCustomCacheDirectory(Path customCacheDirectory) {
        this.customCacheDirectory = customCacheDirectory;
    }

    public static String normalizeAndValidateLanguage(String rawLang) {
        if (StringUtils.isBlank(rawLang)) {
            return "es";
        }
        final String clean = rawLang.trim().toLowerCase(Locale.ROOT);
        if ("es".equals(clean) || "en".equals(clean)) {
            return clean;
        }
        throw new BadRequestException("validation.bulletin.invalid-language");
    }

    public static String buildBulletinFilename(int year, Integer month, String lang, Serie filteredSerie) {
        final boolean isEn = "en".equalsIgnoreCase(lang);
        final String basePrefix;
        if (month != null) {
            if (month < 1 || month > 12) {
                throw new BadRequestException("validation.bulletin.invalid-month");
            }
            final String monthToken = isEn ? MONTHS_EN[month - 1] : MONTHS_ES[month - 1];
            basePrefix = (isEn ? "MONTHLY_BULLETIN_" : "BOLETIN_MENSUAL_") + monthToken + "_" + year;
        } else {
            basePrefix = (isEn ? "ANNUAL_BULLETIN_" : "BOLETIN_ANUAL_") + year;
        }

        if (filteredSerie != null) {
            final String rawSerie = isEn
                ? StringUtils.defaultIfBlank(filteredSerie.getInternationalName(), filteredSerie.getName())
                : filteredSerie.getName();
            final String cleanSerie = sanitizeAsciiToken(rawSerie, isEn ? "SERIES" : "SERIE");
            return basePrefix + "_" + cleanSerie + ".pdf";
        }
        return basePrefix + ".pdf";
    }

    static String sanitizeAsciiToken(String raw, String fallback) {
        if (StringUtils.isBlank(raw)) {
            return fallback;
        }
        final String decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "");
        final String cleaned = decomposed.trim()
            .toUpperCase(Locale.ROOT)
            .replaceAll("[^A-Z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
        return StringUtils.defaultIfBlank(cleaned, fallback);
    }

    public RenderedBulletinFile getOrRenderBulletinPdf(int year, Integer month, UUID serieId, String rawLang) {
        final String lang = normalizeAndValidateLanguage(rawLang);
        final BulletinDatasetSnapshot snapshot = bulletinService.loadDatasetForPdf(year, month, serieId);
        final String filename = buildBulletinFilename(year, month, lang, snapshot.filteredSerie());

        try {
            final Path cacheDir = resolveSafeCacheDir();
            final String cacheHash = buildCacheHash(snapshot, serieId, lang);
            final Path cachedFile = cacheDir.resolve("bulletin-" + cacheHash + ".pdf").normalize();
            if (!cachedFile.startsWith(cacheDir)) {
                throw new IllegalStateException("Invalid bulletin cache path resolution");
            }

            if (Files.isRegularFile(cachedFile) && Files.size(cachedFile) > 0L) {
                return new RenderedBulletinFile(cachedFile, filename);
            }

            final boolean acquired = renderSemaphore.tryAcquire(RENDER_SEMAPHORE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!acquired) {
                throw new BadRequestException("error.bulletin.pdf-generation-busy");
            }
            try {
                if (Files.isRegularFile(cachedFile) && Files.size(cachedFile) > 0L) {
                    return new RenderedBulletinFile(cachedFile, filename);
                }
                renderBulletinToPath(snapshot, lang, cacheDir, cachedFile);
                pruneOldCacheFiles(cacheDir);
                return new RenderedBulletinFile(cachedFile, filename);
            } finally {
                renderSemaphore.release();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bulletin PDF generation interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to generate bulletin PDF for period " + year + "/" + month, ex);
        }
    }

    byte[] generateBulletinPdfBytes(BulletinDatasetSnapshot snapshot, String rawLang) {
        final String lang = normalizeAndValidateLanguage(rawLang);
        try {
            final Path cacheDir = resolveSafeCacheDir();
            final Path tempOut = Files.createTempFile(cacheDir, "bulletin-mem-", ".pdf").normalize();
            if (!tempOut.startsWith(cacheDir)) {
                throw new IllegalStateException("Invalid temporary path");
            }
            try {
                renderBulletinToPath(snapshot, lang, cacheDir, tempOut);
                return Files.readAllBytes(tempOut);
            } finally {
                Files.deleteIfExists(tempOut);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to render bulletin PDF bytes", ex);
        }
    }

    private Path resolveSafeCacheDir() throws IOException {
        final Path base = customCacheDirectory != null
            ? customCacheDirectory
            : Paths.get(System.getProperty("java.io.tmpdir"), "pisac-bulletins-cache");
        final Path normalized = base.toAbsolutePath().normalize();
        Files.createDirectories(normalized);
        return normalized;
    }

    static String buildCacheHash(BulletinDatasetSnapshot snapshot, UUID serieId, String lang) {
        final String fingerprint = LAYOUT_VERSION
            + "|y=" + snapshot.year()
            + "|m=" + (snapshot.month() != null ? snapshot.month() : "ALL")
            + "|s=" + (serieId != null ? serieId : "ALL")
            + "|l=" + lang
            + "|tot=" + snapshot.totalCount()
            + "|inf=" + snapshot.inForceCount()
            + "|can=" + snapshot.cancelledCount()
            + "|ts=" + snapshot.maxLastUpdateEpochMs();
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(fingerprint.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void renderBulletinToPath(
        BulletinDatasetSnapshot snapshot,
        String lang,
        Path cacheDir,
        Path targetFile
    ) throws IOException {
        final boolean isEn = "en".equals(lang);
        final Instant generatedAt = Instant.now();
        final List<Number[]> bandExtents = loadBandExtentsOnce();

        final Path pass1File = Files.createTempFile(cacheDir, "pass1-", ".tmp").normalize();
        final Path pass2File = Files.createTempFile(cacheDir, "pass2-", ".tmp").normalize();
        if (!pass1File.startsWith(cacheDir) || !pass2File.startsWith(cacheDir)) {
            throw new IllegalStateException("Invalid temporary PDF path");
        }

        try {
            // Pasada 1: streaming con immediateFlush=true para memoria constante incluso en boletines anuales extensos
            try (PdfWriter writer = new PdfWriter(pass1File.toFile());
                 PdfDocument pdfDoc = new PdfDocument(writer);
                 Document doc = new Document(pdfDoc, PageSize.A4, true)) {

                doc.setMargins(22f, 36f, 44f, 36f);
                final PdfFont regular = PdfFontFactory.createFont(StandardFonts.HELVETICA);
                final PdfFont bold = PdfFontFactory.createFont(StandardFonts.HELVETICA_BOLD);

                addCoverPage(doc, regular, bold, snapshot, isEn, generatedAt);

                final List<Warning> warnings = snapshot.warnings();
                if (!warnings.isEmpty()) {
                    doc.add(new AreaBreak(AreaBreakType.NEXT_PAGE));
                    int cardsOnCurrentPage = 0;
                    for (int idx = 0; idx < warnings.size(); idx++) {
                        final boolean hasMore = (idx + 1) < warnings.size();
                        final int pageBefore = resolveCurrentLayoutPage(doc, pdfDoc);
                        final boolean isThirdSlot = (cardsOnCurrentPage + 1) >= MAX_CARDS_PER_PAGE;
                        final float bottomGap = (hasMore && !isThirdSlot) ? 5f : 0f;

                        addCompactWarningCard(doc, regular, bold, warnings.get(idx), isEn, bandExtents, bottomGap);

                        final int pageAfter = resolveCurrentLayoutPage(doc, pdfDoc);
                        if (pageAfter > pageBefore) {
                            cardsOnCurrentPage = 1;
                        } else {
                            cardsOnCurrentPage++;
                        }

                        if (hasMore && cardsOnCurrentPage >= MAX_CARDS_PER_PAGE) {
                            doc.add(new AreaBreak(AreaBreakType.NEXT_PAGE));
                            cardsOnCurrentPage = 0;
                        }
                    }
                }
            }

            // Pasada 2: estampado ligero de pie institucional con numeracion exacta "X / Total" en cada pagina
            stampFooterAndPageNumbers(pass1File, pass2File, isEn, generatedAt);
            Files.move(pass2File, targetFile, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pass1File);
            Files.deleteIfExists(pass2File);
        }
    }

    private static void stampFooterAndPageNumbers(
        Path pass1File,
        Path pass2File,
        boolean isEn,
        Instant generatedAt
    ) throws IOException {
        try (PdfReader reader = new PdfReader(pass1File.toFile());
             PdfWriter writer = new PdfWriter(pass2File.toFile());
             PdfDocument pdfDoc = new PdfDocument(reader, writer)) {

            final PdfFont regular = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            final int totalPages = pdfDoc.getNumberOfPages();
            final String platformLine = isEn
                ? "PISAC - Aquatic Safety Information Platform (SHOMAR Venezuela)"
                : "PISAC - Plataforma de Información de Seguridad Acuática (SHOMAR Venezuela)";
            final String generatedPrefix = isEn ? "Generated on " : "Generado el ";
            final String pageWord = isEn ? "Page " : "Página ";
            final String generatedStr = UTC_GENERATED_FMT.format(generatedAt);

            for (int p = 1; p <= totalPages; p++) {
                final PdfPage page = pdfDoc.getPage(p);
                final Rectangle pageSize = page.getPageSize();
                final float left = 36f;
                final float right = pageSize.getWidth() - 36f;
                final float centerX = pageSize.getWidth() / 2f;

                final PdfCanvas pdfCanvas = new PdfCanvas(page);
                pdfCanvas.saveState();
                pdfCanvas.setStrokeColor(SOFT_BORDER);
                pdfCanvas.setLineWidth(0.5f);
                pdfCanvas.moveTo(left, 36f);
                pdfCanvas.lineTo(right, 36f);
                pdfCanvas.stroke();
                pdfCanvas.restoreState();

                try (Canvas canvas = new Canvas(pdfCanvas, pageSize)) {
                    canvas.setFont(regular).setFontSize(8f).setFontColor(MUTED);
                    canvas.showTextAligned(platformLine, centerX, 25f, TextAlignment.CENTER);
                    canvas.showTextAligned(
                        generatedPrefix + generatedStr + "  ·  " + pageWord + p + " / " + totalPages,
                        centerX,
                        15f,
                        TextAlignment.CENTER
                    );
                }
            }
        }
    }

    private void addCoverPage(
        Document doc,
        PdfFont regular,
        PdfFont bold,
        BulletinDatasetSnapshot snapshot,
        boolean isEn,
        Instant generatedAt
    ) {
        addInstitutionalHeaderWithoutQr(doc, regular, bold);

        final SolidLine topRule = new SolidLine(1.2f);
        topRule.setColor(NAVY);
        doc.add(new LineSeparator(topRule).setMarginTop(6f).setMarginBottom(28f));

        final String eyebrow = isEn
            ? "OFFICIAL HISTORICAL ARCHIVE · PISAC"
            : "ARCHIVO HISTÓRICO OFICIAL · PISAC";
        doc.add(new Paragraph(eyebrow)
            .setFont(bold)
            .setFontSize(9.5f)
            .setFontColor(ACCENT_GOLD)
            .setTextAlignment(TextAlignment.CENTER)
            .setMarginBottom(10f));

        final boolean isMonthly = snapshot.month() != null;
        final String mainTitle;
        if (isMonthly) {
            mainTitle = isEn
                ? "MONTHLY BULLETIN OF NAVIGATIONAL WARNINGS\nAND NOTICES TO MARINERS"
                : "BOLETÍN MENSUAL DE ADVERTENCIAS NÁUTICAS\nY AVISOS A LOS NAVEGANTES";
        } else {
            mainTitle = isEn
                ? "ANNUAL BULLETIN OF NAVIGATIONAL WARNINGS\nAND NOTICES TO MARINERS"
                : "BOLETÍN ANUAL DE ADVERTENCIAS NÁUTICAS\nY AVISOS A LOS NAVEGANTES";
        }
        doc.add(new Paragraph(mainTitle)
            .setFont(bold)
            .setFontSize(16.5f)
            .setFontColor(NAVY)
            .setMultipliedLeading(1.25f)
            .setTextAlignment(TextAlignment.CENTER)
            .setMarginBottom(18f));

        // Bloque destacado del periodo
        final String periodLabel;
        if (isMonthly) {
            final String monthName = isEn ? MONTHS_EN[snapshot.month() - 1] : MONTHS_ES[snapshot.month() - 1];
            periodLabel = (isEn ? "PERIOD: " : "PERÍODO: ") + monthName + " " + snapshot.year();
        } else {
            periodLabel = (isEn ? "PERIOD: YEAR " : "PERÍODO: AÑO ") + snapshot.year();
        }

        final Table periodBanner = new Table(UnitValue.createPercentArray(new float[]{100f}))
            .useAllAvailableWidth()
            .setMarginBottom(22f);
        final Cell bannerCell = new Cell()
            .setBackgroundColor(SOFT_BG)
            .setBorder(new SolidBorder(NAVY, 1f))
            .setPadding(12f)
            .setTextAlignment(TextAlignment.CENTER);
        bannerCell.add(new Paragraph(periodLabel)
            .setFont(bold)
            .setFontSize(13.5f)
            .setFontColor(NAVY)
            .setMarginBottom(snapshot.filteredSerie() != null ? 4f : 0f));
        if (snapshot.filteredSerie() != null) {
            final Serie s = snapshot.filteredSerie();
            final String serieDisplay = isEn
                ? StringUtils.defaultIfBlank(s.getInternationalName(), s.getName())
                : s.getName();
            bannerCell.add(new Paragraph((isEn ? "Series: " : "Serie: ") + serieDisplay)
                .setFont(regular)
                .setFontSize(10.5f)
                .setFontColor(MUTED)
                .setMarginBottom(0f));
        }
        periodBanner.addCell(bannerCell);
        doc.add(periodBanner);

        // Tarjetas de resumen estadistico (Total / En vigencia / Canceladas)
        final Table statsTable = new Table(UnitValue.createPercentArray(new float[]{33.33f, 33.33f, 33.34f}))
            .useAllAvailableWidth()
            .setMarginBottom(24f);

        statsTable.addCell(buildStatCard(
            regular,
            bold,
            isEn ? "Total publications" : "Total de publicaciones",
            String.valueOf(snapshot.totalCount()),
            NAVY,
            SOFT_BG,
            SOFT_BORDER
        ));
        statsTable.addCell(buildStatCard(
            regular,
            bold,
            isEn ? "In force" : "En vigencia",
            String.valueOf(snapshot.inForceCount()),
            IN_FORCE_COLOR,
            IN_FORCE_BG,
            IN_FORCE_COLOR
        ));
        statsTable.addCell(buildStatCard(
            regular,
            bold,
            isEn ? "Cancelled" : "Canceladas",
            String.valueOf(snapshot.cancelledCount()),
            CANCELLED_COLOR,
            CANCELLED_BG,
            CANCELLED_COLOR
        ));
        doc.add(statsTable);

        // Nota institucional de alcance historico y ventana temporal UTC
        final UtcPeriodRange range = BulletinService.computeUtcPeriodRange(snapshot.year(), snapshot.month());
        final Instant displayEnd = range.endExclusive().minusSeconds(60);
        final String scopeTitle = isEn ? "Historical Scope and Reference Metadata" : "Alcance Histórico y Metadatos de Referencia";
        final String scopeBody = isEn
            ? "This official bulletin compiles all navigational warnings and notices to mariners published within the selected UTC period, "
                + "including both publications currently in force and those subsequently cancelled, clearly indicating the status of each record."
            : "Este boletín oficial compila la totalidad de las advertencias náuticas y avisos a los navegantes publicados durante el período UTC "
                + "seleccionado, incluyendo tanto las publicaciones actualmente en vigencia como las canceladas con posterioridad, indicando el estado de cada registro.";

        final Table metaBox = new Table(UnitValue.createPercentArray(new float[]{100f}))
            .useAllAvailableWidth()
            .setMarginBottom(18f);
        final Cell metaCell = new Cell()
            .setBackgroundColor(SOFT_BG)
            .setBorder(new SolidBorder(CARD_BORDER, 0.8f))
            .setPadding(12f);
        metaCell.add(new Paragraph(scopeTitle)
            .setFont(bold)
            .setFontSize(10.5f)
            .setFontColor(NAVY)
            .setMarginBottom(6f));
        metaCell.add(new Paragraph(scopeBody)
            .setFont(regular)
            .setFontSize(9.5f)
            .setMultipliedLeading(1.3f)
            .setMarginBottom(8f));
        metaCell.add(new Paragraph()
            .setFontSize(9f)
            .setMarginBottom(3f)
            .add(new Text(isEn ? "UTC Coverage Window : " : "Ventana de cobertura UTC : ").setFont(bold))
            .add(new Text(UTC_DATETIME_FMT.format(range.startInclusive()) + "  -  " + UTC_DATETIME_FMT.format(displayEnd)).setFont(regular)));
        metaCell.add(new Paragraph()
            .setFontSize(9f)
            .setMarginBottom(0f)
            .add(new Text(isEn ? "Generation timestamp (UTC) : " : "Fecha de generación (UTC) : ").setFont(bold))
            .add(new Text(UTC_GENERATED_FMT.format(generatedAt)).setFont(regular)));
        metaBox.addCell(metaCell);
        doc.add(metaBox);

        if (snapshot.warnings().isEmpty()) {
            final String emptyMsg = isEn
                ? "No navigational warnings or notices to mariners were published during this period."
                : "No se registran advertencias náuticas ni avisos a los navegantes publicados en este período.";
            doc.add(new Paragraph(emptyMsg)
                .setFont(bold)
                .setFontSize(10.5f)
                .setFontColor(MUTED)
                .setTextAlignment(TextAlignment.CENTER)
                .setMarginTop(14f));
        }
    }

    private static Cell buildStatCard(
        PdfFont regular,
        PdfFont bold,
        String label,
        String countValue,
        DeviceRgb accentColor,
        DeviceRgb bgColor,
        DeviceRgb borderColor
    ) {
        final Cell cell = new Cell()
            .setBackgroundColor(bgColor)
            .setBorder(new SolidBorder(borderColor, 0.9f))
            .setPadding(10f)
            .setTextAlignment(TextAlignment.CENTER)
            .setVerticalAlignment(VerticalAlignment.MIDDLE);
        cell.add(new Paragraph(countValue)
            .setFont(bold)
            .setFontSize(20f)
            .setFontColor(accentColor)
            .setMarginBottom(3f));
        cell.add(new Paragraph(label)
            .setFont(regular)
            .setFontSize(9.5f)
            .setFontColor(NAVY)
            .setMarginBottom(0f));
        return cell;
    }

    private static void addInstitutionalHeaderWithoutQr(Document doc, PdfFont regular, PdfFont bold) {
        // PISAC: encabezado institucional identico a los boletines individuales pero SIN codigo QR
        final Table headerTable = new Table(UnitValue.createPercentArray(new float[]{22f, 56f, 22f}))
            .useAllAvailableWidth()
            .setBorder(Border.NO_BORDER);

        final Cell logoCell = new Cell().setBorder(Border.NO_BORDER).setVerticalAlignment(VerticalAlignment.MIDDLE);
        final byte[] logoBytes = WarningEnglishPdfService.loadLogoBytes();
        if (logoBytes != null && logoBytes.length > 0) {
            final ImageData logoData = ImageDataFactory.create(logoBytes);
            logoCell.add(new Image(logoData).setWidth(110f));
        }
        headerTable.addCell(logoCell);

        final Paragraph centerText = new Paragraph()
            .setTextAlignment(TextAlignment.CENTER)
            .setMultipliedLeading(1.15f)
            .setFontSize(8f)
            .add(new Text("República Bolivariana de Venezuela\n").setFont(bold))
            .add(new Text("Ministerio del Poder Popular para la Defensa\n").setFont(regular))
            .add(new Text("Armada Bolivariana\n").setFont(regular))
            .add(new Text("Servicio de Hidrografía, Oceanografía, Meteorología y Cartografiado Náutico").setFont(regular));
        headerTable.addCell(new Cell()
            .setBorder(Border.NO_BORDER)
            .setVerticalAlignment(VerticalAlignment.MIDDLE)
            .add(centerText));

        // Celda derecha vacia para mantener centrado exacto del bloque ministerial sin QR
        headerTable.addCell(new Cell().setBorder(Border.NO_BORDER));
        doc.add(headerTable);
    }

    private static int resolveCurrentLayoutPage(Document doc, PdfDocument pdfDoc) {
        if (doc.getRenderer() != null && doc.getRenderer().getCurrentArea() != null) {
            return doc.getRenderer().getCurrentArea().getPageNumber();
        }
        return Math.max(1, pdfDoc.getNumberOfPages());
    }

    private void addCompactWarningCard(
        Document doc,
        PdfFont regular,
        PdfFont bold,
        Warning warning,
        boolean isEn,
        List<Number[]> bandExtents,
        float cardBottomMarginPt
    ) {
        final Div cardDiv = new Div()
            .setKeepTogether(true)
            .setMarginTop(0f)
            .setMarginBottom(cardBottomMarginPt);

        final boolean isCancelled = warning.getStatus() == WarningStatus.CANCELLED;
        final String displayNumber = formatLocalizedWarningNumber(warning, isEn);

        final String headingPrefix;
        if (isCancelled) {
            headingPrefix = isEn
                ? "Warning - Notice Detail (CANCELLED) : "
                : "Detalle de Advertencia - Aviso (CANCELADO) : ";
        } else {
            headingPrefix = isEn
                ? "Warning - Notice Detail : "
                : "Detalle de Advertencia - Aviso : ";
        }

        cardDiv.add(new Paragraph()
            .add(new Text(headingPrefix).setFont(bold).setFontColor(isCancelled ? CANCELLED_COLOR : NAVY))
            .add(new Text(displayNumber).setFont(bold).setFontColor(ColorConstants.BLACK))
            .setFontSize(10f)
            .setMarginTop(0f)
            .setMarginBottom(2f));

        final SolidLine divider = new SolidLine(0.7f);
        divider.setColor(NAVY);
        cardDiv.add(new LineSeparator(divider).setMarginTop(0f).setMarginBottom(4f));

        if (isCancelled) {
            addCancelledBanner(cardDiv, regular, bold, warning, isEn);
        }

        final byte[] quarterMapPng = renderQuarterMapIfAvailable(warning, bandExtents);
        if (quarterMapPng != null && quarterMapPng.length > 0) {
            // Maquetacion compacta a 2 columnas: metadatos a la izquierda y mapa a 1/4 (~192x125 pt sin marco azul) a la derecha
            final Table twoCol = new Table(UnitValue.createPercentArray(new float[]{56f, 44f}))
                .useAllAvailableWidth()
                .setMarginBottom(3.5f);

            final Cell metaCol = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(0f)
                .setPaddingRight(8f)
                .setVerticalAlignment(VerticalAlignment.TOP);
            populateMetadataLines(metaCol, regular, bold, warning, displayNumber, isCancelled, isEn);
            twoCol.addCell(metaCol);

            final Cell mapCol = new Cell()
                .setBorder(Border.NO_BORDER)
                .setPadding(0f)
                .setVerticalAlignment(VerticalAlignment.TOP)
                .setTextAlignment(TextAlignment.RIGHT);
            final Image mapImg = new Image(ImageDataFactory.create(quarterMapPng))
                .setWidth(QUARTER_MAP_PRINT_WIDTH_PT)
                .setHorizontalAlignment(HorizontalAlignment.RIGHT);
            mapCol.add(mapImg);
            twoCol.addCell(mapCol);
            cardDiv.add(twoCol);
        } else {
            final Cell singleWrapper = new Cell().setBorder(Border.NO_BORDER).setPadding(0f);
            populateMetadataLines(singleWrapper, regular, bold, warning, displayNumber, isCancelled, isEn);
            final Table oneCol = new Table(UnitValue.createPercentArray(new float[]{100f}))
                .useAllAvailableWidth()
                .setMarginBottom(3.5f);
            oneCol.addCell(singleWrapper);
            cardDiv.add(oneCol);
        }

        if (warning.getFeatureParts() != null && !warning.getFeatureParts().isEmpty()) {
            int index = 1;
            final int totalParts = warning.getFeatureParts().size();
            for (FeaturePart part : warning.getFeatureParts()) {
                final boolean isLastPart = index == totalParts;
                addFeaturePartBlock(cardDiv, regular, bold, part, totalParts > 1 ? index : 0, isEn, isLastPart);
                index++;
            }
        }

        doc.add(cardDiv);
    }

    private static void addCancelledBanner(
        Div target,
        PdfFont regular,
        PdfFont bold,
        Warning warning,
        boolean isEn
    ) {
        final String cancelledAt;
        if (warning.getCancellationDate() != null) {
            cancelledAt = (isEn ? " — Effective cancellation (UTC): " : " — Cancelación efectiva (UTC): ")
                + UTC_DATETIME_FMT.format(warning.getCancellationDate());
        } else {
            cancelledAt = "";
        }
        final String statusHead = isEn ? "STATUS: CANCELLED" : "ESTADO: CANCELADO";
        final String tail = isEn
            ? ". This warning/notice is no longer in force."
            : ". Esta advertencia/aviso ya no se encuentra en vigencia.";

        target.add(new Paragraph()
            .setBackgroundColor(CANCELLED_BG)
            .setBorder(new SolidBorder(CANCELLED_COLOR, 0.85f))
            .setPadding(3.5f)
            .setMarginBottom(4f)
            .setFontSize(8.4f)
            .setMultipliedLeading(1.15f)
            .add(new Text(statusHead).setFont(bold).setFontColor(CANCELLED_COLOR))
            .add(new Text(cancelledAt + tail).setFont(regular).setFontColor(CANCELLED_COLOR)));
    }

    private void populateMetadataLines(
        Cell target,
        PdfFont regular,
        PdfFont bold,
        Warning warning,
        String displayNumber,
        boolean isCancelled,
        boolean isEn
    ) {
        addMetaParagraph(target, regular, bold, isEn ? "Number" : "Número", displayNumber, true, null);

        final String stateValue = isCancelled
            ? (isEn ? "Cancelled" : "Cancelado")
            : (isEn ? "In force" : "En vigencia");
        addMetaParagraph(
            target,
            regular,
            bold,
            isEn ? "State" : "Estado",
            stateValue,
            true,
            isCancelled ? CANCELLED_COLOR : IN_FORCE_COLOR
        );

        final String areaLine = formatGeneralAreaAndLocalities(warning, isEn);
        if (StringUtils.isNotBlank(areaLine)) {
            addMetaParagraph(target, regular, bold, isEn ? "General area" : "Área general", areaLine, false, null);
        }

        if (warning.getWarningHazardTypeGeneral() != null) {
            addMetaParagraph(
                target,
                regular,
                bold,
                isEn ? "General category" : "Categoría general",
                translateGeneralHazard(warning.getWarningHazardTypeGeneral().name(), isEn ? "en" : "es"),
                false,
                null
            );
        }

        if (warning.getPublicationTime() != null) {
            addMetaParagraph(
                target,
                regular,
                bold,
                isEn ? "Published" : "Publicado",
                UTC_DATETIME_FMT.format(warning.getPublicationTime()),
                false,
                null
            );
        }

        if (warning.getCancellationDate() != null) {
            final String cancelLabel = isCancelled
                ? (isEn ? "Cancelled on" : "Cancelado el")
                : (isEn ? "Scheduled cancellation" : "Cancelación programada");
            addMetaParagraph(
                target,
                regular,
                bold,
                cancelLabel,
                UTC_DATETIME_FMT.format(warning.getCancellationDate()),
                false,
                null
            );
        }

        addReferenceLines(target, regular, bold, warning, isEn);
    }

    private static void addMetaParagraph(
        Cell target,
        PdfFont regular,
        PdfFont bold,
        String label,
        String value,
        boolean boldValue,
        DeviceRgb valueColor
    ) {
        final Text valText = new Text(StringUtils.defaultString(value))
            .setFont(boldValue ? bold : regular);
        if (valueColor != null) {
            valText.setFontColor(valueColor);
        }
        target.add(new Paragraph()
            .setFontSize(8.7f)
            .setMarginTop(0f)
            .setMarginBottom(1.2f)
            .setMultipliedLeading(1.16f)
            .add(new Text(label + " : ").setFont(bold))
            .add(valText));
    }

    private void addReferenceLines(
        Cell target,
        PdfFont regular,
        PdfFont bold,
        Warning warning,
        boolean isEn
    ) {
        if (warning.getWarningReferences() == null || warning.getWarningReferences().isEmpty()) {
            return;
        }
        for (WarningReference ref : warning.getWarningReferences()) {
            if (ref == null || ref.getWarnings() == null || ref.getWarnings().isEmpty()) {
                continue;
            }
            final WarningReferenceCategoryEnum cat = ref.getCategory() != null
                ? ref.getCategory()
                : WarningReferenceCategoryEnum.SOURCE_REFERENCE;
            final String label = switch (cat) {
                case CANCELLATION -> isEn ? "Cancels warnings" : "Cancela a";
                case REPLACEMENT -> isEn ? "Replaces warnings" : "Reemplaza a";
                case IN_FORCE -> isEn ? "In-force warnings" : "En vigencia";
                default -> isEn ? "Referenced warnings" : "Referencias";
            };
            final String refs = ref.getWarnings().stream()
                .sorted(Comparator.comparing(w -> w.getWarningNumber() != null ? w.getWarningNumber() : 0))
                .map(w -> formatLocalizedWarningNumber(w, isEn))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(refs)) {
                addMetaParagraph(target, regular, bold, label, refs, false, null);
            }
        }
    }

    private void addFeaturePartBlock(
        Div target,
        PdfFont regular,
        PdfFont bold,
        FeaturePart part,
        int partIndex,
        boolean isEn,
        boolean isLastPart
    ) {
        final String lang = isEn ? "en" : "es";
        final Table box = new Table(UnitValue.createPercentArray(new float[]{100f}))
            .useAllAvailableWidth()
            .setMarginBottom(isLastPart ? 0f : 2.5f);
        final Cell cell = new Cell()
            .setBorder(new SolidBorder(CARD_BORDER, 0.75f))
            .setPadding(4.5f);

        if (partIndex > 0) {
            cell.add(new Paragraph((isEn ? "Part " : "Parte ") + partIndex)
                .setFont(bold)
                .setFontSize(8.5f)
                .setFontColor(NAVY)
                .setMarginBottom(1.5f));
        }

        if (part.getWarningHazardTypeDetails() != null && !part.getWarningHazardTypeDetails().isEmpty()) {
            final String detailsText = part.getWarningHazardTypeDetails().stream()
                .map(WarningHazardTypeDetails::name)
                .sorted()
                .map(enumName -> translateHazardDetail(enumName, lang))
                .collect(Collectors.joining(" - "));
            cell.add(new Paragraph()
                .setFontSize(8.5f)
                .setMarginBottom(2f)
                .add(new Text(isEn ? "Hazard details : " : "Detalles : ").setFont(bold))
                .add(new Text(detailsText).setFont(regular)));
        }

        final String infoText = extractLocalizedInformationText(part, lang);
        if (StringUtils.isNotBlank(infoText)) {
            cell.add(new Paragraph(infoText)
                .setFont(regular)
                .setFontSize(8.5f)
                .setMultipliedLeading(1.18f)
                .setMarginBottom(2f));
        }

        final String coords = formatPartCoordinates(part, isEn);
        if (StringUtils.isNotBlank(coords)) {
            cell.add(new Paragraph()
                .setFontSize(8.2f)
                .setMarginBottom(1f)
                .add(new Text(isEn ? "Coordinates (WGS-84) : " : "Coordenadas (WGS-84) : ").setFont(bold))
                .add(new Text(coords).setFont(regular)));
        }

        final String periods = formatDateRanges(part.getFixedDateRanges(), isEn);
        if (StringUtils.isNotBlank(periods)) {
            cell.add(new Paragraph()
                .setFontSize(8.2f)
                .setMarginBottom(0f)
                .add(new Text(isEn ? "Validity period : " : "Período de vigencia : ").setFont(bold))
                .add(new Text(periods).setFont(regular)));
        }

        box.addCell(cell);
        target.add(box);
    }

    static String formatLocalizedWarningNumber(Warning warning, boolean isEn) {
        if (warning == null) {
            return "";
        }
        if (warning.getSerie() != null && warning.getYear() != null && String.valueOf(warning.getYear()).length() >= 2) {
            return WarningUtil.generateUsualNumber(warning, isEn);
        }
        final String seriesName = StringUtils.defaultIfBlank(
            warning.getNameOfSeries(),
            isEn ? "WARNING" : "ADVERTENCIA"
        );
        if (warning.getWarningNumber() != null && warning.getYear() != null) {
            final String y = String.valueOf(warning.getYear());
            final String shortY = y.length() >= 2 ? y.substring(y.length() - 2) : y;
            return seriesName + " " + warning.getWarningNumber() + "/" + shortY;
        }
        return seriesName;
    }

    private static String formatGeneralAreaAndLocalities(Warning warning, boolean isEn) {
        final List<String> segments = new ArrayList<>();
        if (warning.getGeneralAreas() != null) {
            final String areas = warning.getGeneralAreas().stream()
                .map(ga -> isEn
                    ? StringUtils.defaultIfBlank(ga.getInternationalName(), ga.getName())
                    : StringUtils.defaultIfBlank(ga.getName(), ga.getInternationalName()))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(areas)) {
                segments.add(areas);
            }
        }
        if (warning.getLocalities() != null && !warning.getLocalities().isEmpty()) {
            final String locs = warning.getLocalities().stream()
                .map(loc -> isEn
                    ? StringUtils.defaultIfBlank(loc.getInternationalName(), loc.getName())
                    : StringUtils.defaultIfBlank(loc.getName(), loc.getInternationalName()))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(locs)) {
                segments.add(locs);
            }
        }
        return String.join(" - ", segments);
    }

    private String translateGeneralHazard(String enumName, String lang) {
        if (translationsRegistry != null) {
            try {
                final String translated = translationsRegistry.getWarningHazardTypeGeneralByEnumNameAndLang(enumName, lang);
                if (StringUtils.isNotBlank(translated)) {
                    return translated;
                }
            } catch (Exception ignored) {
                // Fallback seguro
            }
        }
        return humanizeEnum(enumName);
    }

    private String translateHazardDetail(String enumName, String lang) {
        if (translationsRegistry != null) {
            try {
                final String translated = translationsRegistry.getWarningHazardTypeDetailsByEnumNameAndLang(enumName, lang);
                if (StringUtils.isNotBlank(translated)) {
                    return translated;
                }
            } catch (Exception ignored) {
                // Fallback seguro
            }
        }
        return humanizeEnum(enumName);
    }

    private static String humanizeEnum(String enumName) {
        if (StringUtils.isBlank(enumName)) {
            return "";
        }
        final String lower = enumName.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    static String extractLocalizedInformationText(FeaturePart part, String lang) {
        if (part == null || part.getInformation() == null || part.getInformation().isEmpty()) {
            return "";
        }
        String candidate = part.getInformation().stream()
            .filter(lt -> lt != null && lang.equalsIgnoreCase(lt.getLanguage()) && StringUtils.isNotBlank(lt.getText()))
            .map(LocalizedText::getText)
            .findFirst()
            .orElse(null);

        if (StringUtils.isBlank(candidate)) {
            candidate = part.getInformation().stream()
                .filter(lt -> lt != null && StringUtils.isNotBlank(lt.getText()))
                .map(LocalizedText::getText)
                .findFirst()
                .orElse("");
        }
        return WarningEnglishPdfService.htmlToPlainTextPreservingBreaks(candidate);
    }

    private static String formatDateRanges(Collection<FixedDateRange> ranges, boolean isEn) {
        if (ranges == null || ranges.isEmpty()) {
            return "";
        }
        final List<String> formatted = new ArrayList<>();
        for (FixedDateRange r : ranges) {
            if (r == null || (r.getDateStart() == null && r.getDateEnd() == null)) {
                continue;
            }
            final StringBuilder sb = new StringBuilder();
            if (r.getDateStart() != null) {
                sb.append(isEn ? "From " : "Desde ").append(DATE_FMT.format(r.getDateStart()));
                if (r.getTimeOfDayStart() != null) {
                    sb.append(' ').append(r.getTimeOfDayStart());
                }
            }
            if (r.getDateEnd() != null) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(isEn ? "to " : "hasta ").append(DATE_FMT.format(r.getDateEnd()));
                if (r.getTimeOfDayEnd() != null) {
                    sb.append(' ').append(r.getTimeOfDayEnd());
                }
            }
            if (StringUtils.isNotBlank(r.getTimezone())) {
                sb.append(" (").append(r.getTimezone()).append(')');
            }
            formatted.add(sb.toString());
        }
        return String.join(" ; ", formatted);
    }

    private static String formatPartCoordinates(FeaturePart part, boolean isEn) {
        final List<Geometry> geoms = new ArrayList<>();
        if (part.getGeometries() != null) {
            for (Feature f : part.getGeometries()) {
                if (f != null && f.getGeometry() != null && !f.getGeometry().isEmpty()) {
                    geoms.add(f.getGeometry());
                }
            }
        }
        if (geoms.isEmpty() && part.getAffectedAreas() != null) {
            for (Feature f : part.getAffectedAreas()) {
                if (f != null && f.getGeometry() != null && !f.getGeometry().isEmpty()) {
                    geoms.add(f.getGeometry());
                }
            }
        }
        if (geoms.isEmpty()) {
            return "";
        }

        final List<String> groups = new ArrayList<>();
        for (Geometry g : geoms) {
            final Coordinate[] coords = g.getCoordinates();
            if (coords == null || coords.length == 0) {
                continue;
            }
            final int distinctLimit = (g instanceof Polygon || g instanceof MultiPolygon) && coords.length > 1
                ? coords.length - 1
                : coords.length;
            if (distinctLimit <= 8) {
                final List<String> pts = new ArrayList<>();
                for (int i = 0; i < distinctLimit; i++) {
                    pts.add(WarningEnglishPdfService.formatCoordDdm(coords[i]));
                }
                groups.add(String.join(", ", pts));
            } else {
                final Coordinate centroid = g.getCentroid().getCoordinate();
                groups.add((isEn ? "Center " : "Centro ")
                    + WarningEnglishPdfService.formatCoordDdm(centroid)
                    + " (" + distinctLimit + (isEn ? " vertices)" : " vértices)"));
            }
        }
        return String.join(" ; ", groups);
    }

    private List<Number[]> loadBandExtentsOnce() {
        if (!wmsFetchEnabled || cartographyService == null) {
            return List.of();
        }
        try {
            final List<Number[]> fetched = cartographyService.getBandExtents();
            return fetched != null ? fetched : List.of();
        } catch (Exception | LinkageError | InternalError ex) {
            log.debug("Indice de cobertura por banda no disponible para boletin PDF: {}", ex.getMessage());
            return List.of();
        }
    }

    private byte[] renderQuarterMapIfAvailable(Warning warning, List<Number[]> bandExtents) {
        final List<Geometry> geometries3857 = collectGeometriesIn3857(warning);
        if (geometries3857.isEmpty()) {
            return null;
        }
        try {
            return renderQuarterMapPng(geometries3857, bandExtents);
        } catch (Exception | LinkageError | InternalError ex) {
            log.warn("No se pudo renderizar mapa 1/4 para boletin PDF del aviso {}: {}", warning.getId(), ex.getMessage());
            return null;
        }
    }

    private byte[] renderQuarterMapPng(List<Geometry> geometries3857, List<Number[]> bandExtents) throws IOException {
        final Envelope totalEnv = new Envelope();
        for (Geometry g : geometries3857) {
            totalEnv.expandToInclude(g.getEnvelopeInternal());
        }
        final double[] rawExtent3857 = new double[]{
            totalEnv.getMinX(), totalEnv.getMinY(), totalEnv.getMaxX(), totalEnv.getMaxY()
        };

        final ResolvedWmsCanvas resolved = resolveQuarterWmsCanvas(rawExtent3857, bandExtents);
        final double[] bbox = resolved.bbox3857();
        final BufferedImage canvas = new BufferedImage(
            QUARTER_MAP_WIDTH_PX,
            QUARTER_MAP_HEIGHT_PX,
            BufferedImage.TYPE_INT_ARGB
        );

        final Graphics2D g2 = canvas.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            if (resolved.image() != null) {
                // PISAC: fondo marino #E3F4FA bajo carta transparente a 1/4 (460x300 px), sin marco azul exterior
                g2.setColor(WATER_BG_AWT);
                g2.fillRect(0, 0, QUARTER_MAP_WIDTH_PX, QUARTER_MAP_HEIGHT_PX);
                g2.drawImage(resolved.image(), 0, 0, QUARTER_MAP_WIDTH_PX, QUARTER_MAP_HEIGHT_PX, null);
            } else {
                drawQuarterSchematicBackground(g2, bbox);
            }
            drawQuarterVectorGeometries(g2, geometries3857, bbox);
        } finally {
            g2.dispose();
        }

        final ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        ImageIO.write(canvas, "png", out);
        return out.toByteArray();
    }

    private ResolvedWmsCanvas resolveQuarterWmsCanvas(double[] rawExtent3857, List<Number[]> bandExtents) {
        final PdfBandFrame initialFrame = PdfCartographyFrameResolver.resolveSingleBandPdfFrame(
            rawExtent3857, QUARTER_MAP_WIDTH_PX, QUARTER_MAP_HEIGHT_PX, WMS_DPI, bandExtents, 6
        );

        if (!wmsFetchEnabled || cartographyProperties == null
            || StringUtils.isBlank(cartographyProperties.getGeoserverUrl())) {
            return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
        }

        try {
            final URI baseUri = URI.create(cartographyProperties.getGeoserverUrl().trim());
            if (!WarningEnglishPdfService.isAllowedLocalGeoserverUri(baseUri)) {
                return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
            }
            final String workspace = StringUtils.defaultIfBlank(cartographyProperties.getGeoserverWorkspace(), "pisac_shn");
            final String layerGroup = StringUtils.defaultIfBlank(
                cartographyProperties.getGeoserverPdfLayerGroup(), "cartografia_ve_pdf"
            );

            BufferedImage bestBandImage = null;
            double[] bestBandBbox = initialFrame.bbox3857();
            double bestEmptyRatio = Double.POSITIVE_INFINITY;

            if (bandExtents != null && !bandExtents.isEmpty()) {
                int maxBand = 6;
                while (maxBand >= 2) {
                    final PdfBandFrame frame = (maxBand == 6)
                        ? initialFrame
                        : PdfCartographyFrameResolver.resolveSingleBandPdfFrame(
                            rawExtent3857, QUARTER_MAP_WIDTH_PX, QUARTER_MAP_HEIGHT_PX, WMS_DPI, bandExtents, maxBand
                        );
                    if (frame.band() == null || frame.band() > maxBand) {
                        break;
                    }
                    final String bandLayer = workspace + ":banda" + frame.band();
                    final BufferedImage bandImg = executeQuarterWmsGetMap(
                        baseUri, workspace, bandLayer, WarningEnglishPdfService.WMS_SINGLE_BAND_STYLE, frame.bbox3857()
                    );
                    if (bandImg != null) {
                        final double emptyRatio = PdfCartographyFrameResolver.measureEmptyRatio(bandImg);
                        if (emptyRatio <= PdfCartographyFrameResolver.PDF_MAX_EMPTY_RATIO) {
                            return new ResolvedWmsCanvas(bandImg, frame.bbox3857());
                        }
                        if (emptyRatio < bestEmptyRatio) {
                            bestEmptyRatio = emptyRatio;
                            bestBandImage = bandImg;
                            bestBandBbox = frame.bbox3857();
                        }
                    }
                    maxBand = frame.band() - 1;
                }

                if (bestBandImage != null && bestEmptyRatio < FALLBACK_GROUP_EMPTY_THRESHOLD) {
                    return new ResolvedWmsCanvas(bestBandImage, bestBandBbox);
                }
            }

            final BufferedImage groupImg = executeQuarterWmsGetMap(
                baseUri, workspace, workspace + ":" + layerGroup, WarningEnglishPdfService.WMS_GROUP_DEFAULT_STYLE, initialFrame.bbox3857()
            );
            if (groupImg != null) {
                final double groupEmpty = PdfCartographyFrameResolver.measureEmptyRatio(groupImg);
                if (bestBandImage == null || groupEmpty <= bestEmptyRatio) {
                    return new ResolvedWmsCanvas(groupImg, initialFrame.bbox3857());
                }
            }
            if (bestBandImage != null && bestEmptyRatio < 1.0) {
                return new ResolvedWmsCanvas(bestBandImage, bestBandBbox);
            }
            return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
        } catch (Exception ex) {
            log.debug("WMS local no disponible para mapa 1/4 de boletin PDF: {}", ex.getMessage());
            return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
        }
    }

    static URI buildQuarterWmsGetMapUri(
        URI baseUri,
        String workspace,
        String layersParam,
        String stylesParam,
        double[] bbox
    ) {
        final String base = StringUtils.stripEnd(baseUri.toString(), "/");
        final String bboxStr = String.format(
            Locale.ROOT, "%.3f,%.3f,%.3f,%.3f", bbox[0], bbox[1], bbox[2], bbox[3]
        );
        final String encodedStyle = URLEncoder.encode(StringUtils.defaultString(stylesParam), StandardCharsets.UTF_8);
        final String query = "SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap"
            + "&FORMAT=image%2Fpng&TRANSPARENT=true&SRS=EPSG%3A3857"
            + "&LAYERS=" + URLEncoder.encode(layersParam, StandardCharsets.UTF_8)
            + "&STYLES=" + encodedStyle
            + "&WIDTH=" + QUARTER_MAP_WIDTH_PX + "&HEIGHT=" + QUARTER_MAP_HEIGHT_PX
            + "&FORMAT_OPTIONS=dpi%3A" + WMS_DPI
            + "&BBOX=" + URLEncoder.encode(bboxStr, StandardCharsets.UTF_8);
        return URI.create(base + "/" + workspace + "/wms?" + query);
    }

    private static BufferedImage executeQuarterWmsGetMap(
        URI baseUri,
        String workspace,
        String layersParam,
        String stylesParam,
        double[] bbox
    ) throws IOException {
        final URI wmsUri = buildQuarterWmsGetMapUri(baseUri, workspace, layersParam, stylesParam, bbox);
        final HttpURLConnection conn = (HttpURLConnection) wmsUri.toURL().openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(WMS_CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(WMS_READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(false);
        try {
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            final String contentType = conn.getContentType();
            if (contentType == null || !contentType.toLowerCase(Locale.ROOT).contains("image/png")) {
                return null;
            }
            try (InputStream in = conn.getInputStream()) {
                return ImageIO.read(in);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static List<Geometry> collectGeometriesIn3857(Warning warning) {
        final List<Geometry> list = new ArrayList<>();
        if (warning.getFeatureParts() == null) {
            return list;
        }
        for (FeaturePart part : warning.getFeatureParts()) {
            addFeaturesIn3857(part.getGeometries(), list);
            addFeaturesIn3857(part.getAffectedAreas(), list);
        }
        return list;
    }

    private static void addFeaturesIn3857(Set<Feature> features, List<Geometry> target) {
        if (features == null) {
            return;
        }
        for (Feature f : features) {
            if (f == null || f.getGeometry() == null || f.getGeometry().isEmpty()) {
                continue;
            }
            final Geometry clone = f.getGeometry().copy();
            final Envelope env = clone.getEnvelopeInternal();
            if (Math.abs(env.getMinX()) <= 180.0 && Math.abs(env.getMaxX()) <= 180.0
                && Math.abs(env.getMinY()) <= 90.0 && Math.abs(env.getMaxY()) <= 90.0
                && (env.getMinX() != 0.0 || env.getMinY() != 0.0)) {
                clone.apply((Coordinate coord) -> {
                    final double[] m = PdfCartographyFrameResolver.toMercator3857(coord.x, coord.y);
                    coord.x = m[0];
                    coord.y = m[1];
                });
                clone.geometryChanged();
            }
            target.add(clone);
        }
    }

    private static void drawQuarterSchematicBackground(Graphics2D g2, double[] bbox) {
        g2.setColor(WATER_BG_AWT);
        g2.fillRect(0, 0, QUARTER_MAP_WIDTH_PX, QUARTER_MAP_HEIGHT_PX);

        g2.setColor(new java.awt.Color(186, 214, 232));
        g2.setStroke(new BasicStroke(0.8f));
        for (int i = 1; i < 4; i++) {
            final int x = (QUARTER_MAP_WIDTH_PX * i) / 4;
            final int y = (QUARTER_MAP_HEIGHT_PX * i) / 4;
            g2.drawLine(x, 0, x, QUARTER_MAP_HEIGHT_PX);
            g2.drawLine(0, y, QUARTER_MAP_WIDTH_PX, y);
        }

        final double[] sw = PdfCartographyFrameResolver.toWgs84LonLat(bbox[0], bbox[1]);
        final double[] ne = PdfCartographyFrameResolver.toWgs84LonLat(bbox[2], bbox[3]);
        g2.setColor(new java.awt.Color(37, 55, 70));
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        g2.drawString(WarningEnglishPdfService.formatCoordDdm(new Coordinate(ne[0], ne[1])), QUARTER_MAP_WIDTH_PX - 150, 16);
        g2.drawString(WarningEnglishPdfService.formatCoordDdm(new Coordinate(sw[0], sw[1])), 8, QUARTER_MAP_HEIGHT_PX - 8);
    }

    private static void drawQuarterVectorGeometries(Graphics2D g2, List<Geometry> geometries3857, double[] bbox) {
        final java.awt.Color strokeColor = new java.awt.Color(217, 38, 38);
        final java.awt.Color fillColor = new java.awt.Color(217, 38, 38, 64);
        for (Geometry geom : geometries3857) {
            drawQuarterSingleGeometry(g2, geom, bbox, strokeColor, fillColor);
        }
    }

    private static void drawQuarterSingleGeometry(
        Graphics2D g2,
        Geometry geom,
        double[] bbox,
        java.awt.Color strokeColor,
        java.awt.Color fillColor
    ) {
        if (geom instanceof org.locationtech.jts.geom.Point pt) {
            final int[] px = toQuarterPixel(pt.getX(), pt.getY(), bbox);
            g2.setColor(java.awt.Color.WHITE);
            g2.fillOval(px[0] - 7, px[1] - 7, 14, 14);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(2.2f));
            g2.drawOval(px[0] - 7, px[1] - 7, 14, 14);
            g2.fillOval(px[0] - 3, px[1] - 3, 6, 6);
        } else if (geom instanceof MultiPoint mp) {
            for (int i = 0; i < mp.getNumGeometries(); i++) {
                drawQuarterSingleGeometry(g2, mp.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        } else if (geom instanceof LineString ls) {
            final Path2D path = buildQuarterPath(ls.getCoordinates(), bbox, false);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(path);
        } else if (geom instanceof MultiLineString mls) {
            for (int i = 0; i < mls.getNumGeometries(); i++) {
                drawQuarterSingleGeometry(g2, mls.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        } else if (geom instanceof Polygon poly) {
            final Path2D extPath = buildQuarterPath(poly.getExteriorRing().getCoordinates(), bbox, true);
            g2.setColor(fillColor);
            g2.fill(extPath);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(extPath);
        } else if (geom instanceof MultiPolygon mpoly) {
            for (int i = 0; i < mpoly.getNumGeometries(); i++) {
                drawQuarterSingleGeometry(g2, mpoly.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        }
    }

    private static Path2D buildQuarterPath(Coordinate[] coords, double[] bbox, boolean close) {
        final Path2D path = new Path2D.Double();
        for (int i = 0; i < coords.length; i++) {
            final int[] px = toQuarterPixel(coords[i].x, coords[i].y, bbox);
            if (i == 0) {
                path.moveTo(px[0], px[1]);
            } else {
                path.lineTo(px[0], px[1]);
            }
        }
        if (close) {
            path.closePath();
        }
        return path;
    }

    private static int[] toQuarterPixel(double mx, double my, double[] bbox) {
        final double nx = (mx - bbox[0]) / (bbox[2] - bbox[0]);
        final double ny = (bbox[3] - my) / (bbox[3] - bbox[1]);
        return new int[]{
            (int) Math.round(nx * QUARTER_MAP_WIDTH_PX),
            (int) Math.round(ny * QUARTER_MAP_HEIGHT_PX)
        };
    }

    private static void pruneOldCacheFiles(Path cacheDir) {
        try (Stream<Path> stream = Files.list(cacheDir)) {
            final List<Path> pdfFiles = stream
                .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".pdf"))
                .sorted(Comparator.comparingLong((Path p) -> {
                    try {
                        return Files.getLastModifiedTime(p).toMillis();
                    } catch (IOException ex) {
                        return 0L;
                    }
                }).reversed())
                .toList();

            for (int i = MAX_CACHED_PDF_FILES; i < pdfFiles.size(); i++) {
                final Path candidate = pdfFiles.get(i).normalize();
                if (candidate.startsWith(cacheDir)) {
                    Files.deleteIfExists(candidate);
                }
            }
        } catch (IOException ex) {
            log.debug("No se pudo depurar cache temporal de boletines PDF: {}", ex.getMessage());
        }
    }
}
