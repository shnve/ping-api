package fr.shom.ping.service;

import com.itextpdf.barcodes.BarcodeQRCode;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.io.image.ImageData;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.draw.SolidLine;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.borders.SolidBorder;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Image;
import com.itextpdf.layout.element.LineSeparator;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.element.Text;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;
import fr.shom.ping.PingApiTranslationsRegistry;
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
import fr.shom.ping.properties.SubscriptionNotificationProperties;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

// PISAC (spec-009 D-3): generador server-side de boletines PDF en ingles (iText 8.0.2 + BarcodeQRCode + captura WMS local resiliente)
@Service
@RequiredArgsConstructor
@Slf4j
public class WarningEnglishPdfService {

    public static final String PDF_LOGO_CLASSPATH = "pdf/logo_pdf.png";
    static final String WMS_SINGLE_BAND_STYLE = "raster";
    static final String WMS_GROUP_DEFAULT_STYLE = "";

    private static volatile boolean logoLoaded = false;
    private static volatile byte[] cachedLogoBytes = null;

    private static final double EARTH_RADIUS_M = 6378137.0;
    private static final int MAP_WIDTH_PX = 920;
    private static final int MAP_HEIGHT_PX = 600;
    private static final int WMS_DPI = 181;
    private static final int WMS_CONNECT_TIMEOUT_MS = 1500;
    private static final int WMS_READ_TIMEOUT_MS = 2500;
    private static final java.awt.Color WATER_BG_AWT = new java.awt.Color(227, 244, 250);
    private static final double FALLBACK_GROUP_EMPTY_THRESHOLD = 0.85;

    private record ResolvedWmsCanvas(BufferedImage image, double[] bbox3857) {
    }

    private static final DeviceRgb NAVY = new DeviceRgb(0, 43, 92);
    private static final DeviceRgb MUTED = new DeviceRgb(71, 85, 105);
    private static final DeviceRgb CANCELLED_BG = new DeviceRgb(254, 242, 242);
    private static final DeviceRgb CANCELLED_BORDER = new DeviceRgb(185, 28, 28);
    private static final DeviceRgb IN_FORCE_TEXT = new DeviceRgb(21, 128, 61);

    private static final DateTimeFormatter UTC_DATETIME_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_GENERATED_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_FMT =
        DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ENGLISH);

    private final PingApiTranslationsRegistry translationsRegistry;
    private final SubscriptionNotificationProperties subscriptionNotificationProperties;
    private final CartographyProperties cartographyProperties;
    private final CartographyService cartographyService;

    private boolean wmsFetchEnabled = true;

    void setWmsFetchEnabled(boolean wmsFetchEnabled) {
        this.wmsFetchEnabled = wmsFetchEnabled;
    }

    public byte[] generateEnglishBulletinPdf(Warning warning, boolean cancellationBulletin) {
        final ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        final String sharedUrl = buildWarningPortalUrl(warning);
        final String intlNumber = formatInternationalWarningNumber(warning);
        final boolean isCancelled = cancellationBulletin || warning.getStatus() == WarningStatus.CANCELLED;

        try {
            final PdfWriter writer = new PdfWriter(baos);
            final PdfDocument pdfDoc = new PdfDocument(writer);
            try (Document doc = new Document(pdfDoc, PageSize.A4)) {
                doc.setMargins(24, 38, 48, 38);
                final PdfFont regular = PdfFontFactory.createFont(StandardFonts.HELVETICA);
                final PdfFont bold = PdfFontFactory.createFont(StandardFonts.HELVETICA_BOLD);

                addInstitutionalHeader(doc, pdfDoc, regular, bold, sharedUrl);

                final String headingPrefix = isCancelled
                    ? "Warning - Notice Detail (CANCELLED) : "
                    : "Warning - Notice Detail : ";
                doc.add(new Paragraph()
                    .add(new Text(headingPrefix).setFont(bold).setFontColor(isCancelled ? CANCELLED_BORDER : NAVY))
                    .add(new Text(intlNumber).setFont(regular).setFontColor(ColorConstants.BLACK))
                    .setFontSize(11f)
                    .setMarginTop(4f)
                    .setMarginBottom(4f));

                final SolidLine dividerLine = new SolidLine(0.8f);
                dividerLine.setColor(NAVY);
                doc.add(new LineSeparator(dividerLine).setMarginBottom(8f));

                if (isCancelled) {
                    addCancelledBanner(doc, regular, bold, warning);
                }

                addMapSnapshotIfAvailable(doc, warning);
                addWarningMetadataAndParts(doc, regular, bold, warning, intlNumber, isCancelled);
                addDocumentFooterSummary(doc, regular, sharedUrl);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to generate English PDF bulletin for warning " + warning.getId(), ex);
        }
        return baos.toByteArray();
    }

    public String buildAttachmentFilename(Warning warning, boolean cancellationBulletin) {
        final Serie serie = warning.getSerie();
        final String rawSerieName = serie != null
            ? StringUtils.defaultIfBlank(serie.getInternationalName(), serie.getName())
            : StringUtils.defaultIfBlank(warning.getNameOfSeries(), "WARNING");
        final String cleanSerie = sanitizeFilenameToken(rawSerieName);
        final String numPart = warning.getWarningNumber() != null ? String.valueOf(warning.getWarningNumber()) : "0";
        final String yearStr = warning.getYear() != null ? String.valueOf(warning.getYear()) : "";
        final String shortYear = yearStr.length() >= 2 ? yearStr.substring(yearStr.length() - 2) : yearStr;
        final String suffix = (cancellationBulletin || warning.getStatus() == WarningStatus.CANCELLED) ? "_CANCELLED" : "";
        final String numberBlock = StringUtils.isNotBlank(shortYear) ? "_" + numPart + "_" + shortYear : "_" + numPart;
        return cleanSerie + numberBlock + suffix + ".pdf";
    }

    public String buildWarningPortalUrl(Warning warning) {
        final String root = subscriptionNotificationProperties != null
            && StringUtils.isNotBlank(subscriptionNotificationProperties.getEmailFrontLinkRoot())
            ? StringUtils.stripEnd(subscriptionNotificationProperties.getEmailFrontLinkRoot().trim(), "/")
            : "https://pisac.shn.gob.ve";
        final String path = subscriptionNotificationProperties != null
            && StringUtils.isNotBlank(subscriptionNotificationProperties.getEmailAccessWarningLink())
            ? subscriptionNotificationProperties.getEmailAccessWarningLink().trim()
            : "/avurnav-notice/";
        final String normalizedPath = path.startsWith("/") ? path : "/" + path;
        return root + normalizedPath + (warning.getId() != null ? warning.getId() : "");
    }

    public static String formatInternationalWarningNumber(Warning warning) {
        if (warning == null) {
            return "";
        }
        if (warning.getSerie() != null) {
            return WarningUtil.generateUsualNumber(warning, true);
        }
        final String seriesName = StringUtils.defaultIfBlank(warning.getNameOfSeries(), "WARNING");
        if (warning.getWarningNumber() != null && warning.getYear() != null) {
            final String y = String.valueOf(warning.getYear());
            return seriesName + " " + warning.getWarningNumber() + "/" + (y.length() >= 2 ? y.substring(y.length() - 2) : y);
        }
        return seriesName;
    }

    private void addInstitutionalHeader(
        Document doc,
        PdfDocument pdfDoc,
        PdfFont regular,
        PdfFont bold,
        String sharedUrl
    ) {
        final Table headerTable = new Table(UnitValue.createPercentArray(new float[]{22f, 56f, 22f}))
            .useAllAvailableWidth()
            .setBorder(Border.NO_BORDER);

        final Cell logoCell = new Cell().setBorder(Border.NO_BORDER).setVerticalAlignment(VerticalAlignment.MIDDLE);
        final byte[] logoBytes = loadLogoBytes();
        if (logoBytes != null && logoBytes.length > 0) {
            final ImageData logoData = ImageDataFactory.create(logoBytes);
            final Image logoImg = new Image(logoData).setWidth(110f);
            logoCell.add(logoImg);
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

        final Cell qrCell = new Cell()
            .setBorder(Border.NO_BORDER)
            .setVerticalAlignment(VerticalAlignment.MIDDLE)
            .setTextAlignment(TextAlignment.RIGHT);
        if (StringUtils.isNotBlank(sharedUrl)) {
            final BarcodeQRCode qrCode = new BarcodeQRCode(sharedUrl);
            final Image qrImg = new Image(qrCode.createFormXObject(ColorConstants.BLACK, pdfDoc))
                .setWidth(56f)
                .setHeight(56f)
                .setHorizontalAlignment(HorizontalAlignment.RIGHT);
            qrCell.add(qrImg);
        }
        headerTable.addCell(qrCell);
        doc.add(headerTable);
    }

    private void addCancelledBanner(Document doc, PdfFont regular, PdfFont bold, Warning warning) {
        final String cancelledAt = warning.getCancellationDate() != null
            ? " — Effective cancellation (UTC): " + UTC_DATETIME_FMT.format(warning.getCancellationDate())
            : "";
        final Paragraph banner = new Paragraph()
            .setBackgroundColor(CANCELLED_BG)
            .setBorder(new SolidBorder(CANCELLED_BORDER, 1f))
            .setPadding(6f)
            .setMarginBottom(8f)
            .setFontSize(9.5f)
            .add(new Text("STATUS: CANCELLED").setFont(bold).setFontColor(CANCELLED_BORDER))
            .add(new Text(cancelledAt + ". This warning/notice is no longer in force.")
                .setFont(regular)
                .setFontColor(CANCELLED_BORDER));
        doc.add(banner);
    }

    private void addMapSnapshotIfAvailable(Document doc, Warning warning) {
        final List<Geometry> geometries3857 = collectGeometriesIn3857(warning);
        if (geometries3857.isEmpty()) {
            return;
        }
        try {
            final byte[] mapPng = renderMapPng(geometries3857);
            if (mapPng != null && mapPng.length > 0) {
                final Image mapImg = new Image(ImageDataFactory.create(mapPng))
                    .setWidth(430f)
                    .setHorizontalAlignment(HorizontalAlignment.CENTER)
                    .setMarginBottom(10f);
                doc.add(mapImg);
            }
        } catch (Exception | LinkageError | InternalError ex) {
            log.warn("No se pudo renderizar recuadro cartografico para PDF del aviso {}: {}",
                warning.getId(), ex.getMessage());
        }
    }

    private void addWarningMetadataAndParts(
        Document doc,
        PdfFont regular,
        PdfFont bold,
        Warning warning,
        String intlNumber,
        boolean isCancelled
    ) {
        addLabeledLine(doc, regular, bold, "Number", intlNumber, true);

        final String areaLine = formatGeneralAreaAndLocalitiesEn(warning);
        if (StringUtils.isNotBlank(areaLine)) {
            addLabeledLine(doc, regular, bold, "General area", areaLine, false);
        }

        if (warning.getWarningHazardTypeGeneral() != null) {
            addLabeledLine(
                doc,
                regular,
                bold,
                "General category",
                translateGeneralHazardEn(warning.getWarningHazardTypeGeneral().name()),
                false
            );
        }

        addReferenceLinesEn(doc, regular, bold, warning);

        if (warning.getCancellationDate() != null) {
            final String cancelLabel = isCancelled ? "Cancelled on" : "Scheduled cancellation";
            addLabeledLine(doc, regular, bold, cancelLabel, UTC_DATETIME_FMT.format(warning.getCancellationDate()), false);
        }

        doc.add(new Paragraph()
            .add(new Text("Details :").setFont(bold))
            .setFontSize(10f)
            .setMarginTop(6f)
            .setMarginBottom(4f));

        if (warning.getFeatureParts() != null) {
            int index = 1;
            final int totalParts = warning.getFeatureParts().size();
            for (FeaturePart part : warning.getFeatureParts()) {
                addFeaturePartBlockEn(doc, regular, bold, part, totalParts > 1 ? index : 0);
                index++;
            }
        }

        final Paragraph stateParagraph = new Paragraph()
            .setFontSize(9.5f)
            .setMarginTop(6f)
            .setMarginBottom(2f)
            .add(new Text("State : ").setFont(bold))
            .add(new Text(isCancelled ? "Cancelled" : "In force")
                .setFont(bold)
                .setFontColor(isCancelled ? CANCELLED_BORDER : IN_FORCE_TEXT));
        doc.add(stateParagraph);

        if (warning.getPublicationTime() != null) {
            addLabeledLine(doc, regular, bold, "Published", UTC_DATETIME_FMT.format(warning.getPublicationTime()), false);
        }
    }

    private void addFeaturePartBlockEn(
        Document doc,
        PdfFont regular,
        PdfFont bold,
        FeaturePart part,
        int partIndex
    ) {
        final Table box = new Table(UnitValue.createPercentArray(new float[]{100f}))
            .useAllAvailableWidth()
            .setMarginBottom(6f);
        final Cell cell = new Cell()
            .setBorder(new SolidBorder(new DeviceRgb(226, 232, 240), 0.75f))
            .setPadding(7f);

        if (partIndex > 0) {
            cell.add(new Paragraph("Part " + partIndex)
                .setFont(bold)
                .setFontSize(9f)
                .setFontColor(NAVY)
                .setMarginBottom(3f));
        }

        if (part.getWarningHazardTypeDetails() != null && !part.getWarningHazardTypeDetails().isEmpty()) {
            final String detailsText = part.getWarningHazardTypeDetails().stream()
                .map(WarningHazardTypeDetails::name)
                .sorted()
                .map(this::translateHazardDetailEn)
                .collect(Collectors.joining(" - "));
            cell.add(new Paragraph()
                .setFontSize(9.5f)
                .setMarginBottom(3f)
                .add(new Text("Hazard details : ").setFont(bold))
                .add(new Text(detailsText).setFont(regular)));
        }

        final String infoEn = extractEnglishInformationText(part);
        if (StringUtils.isNotBlank(infoEn)) {
            cell.add(new Paragraph(infoEn)
                .setFont(regular)
                .setFontSize(9.5f)
                .setMultipliedLeading(1.25f)
                .setMarginBottom(4f));
        }

        final String coordsEn = formatPartCoordinatesEn(part);
        if (StringUtils.isNotBlank(coordsEn)) {
            cell.add(new Paragraph()
                .setFontSize(9f)
                .setMarginBottom(2f)
                .add(new Text("Coordinates (WGS-84) : ").setFont(bold))
                .add(new Text(coordsEn).setFont(regular)));
        }

        final String periodsEn = formatDateRangesEn(part.getFixedDateRanges());
        if (StringUtils.isNotBlank(periodsEn)) {
            cell.add(new Paragraph()
                .setFontSize(9f)
                .setMarginBottom(0f)
                .add(new Text("Validity period : ").setFont(bold))
                .add(new Text(periodsEn).setFont(regular)));
        }

        box.addCell(cell);
        doc.add(box);
    }

    private void addReferenceLinesEn(Document doc, PdfFont regular, PdfFont bold, Warning warning) {
        if (warning.getWarningReferences() == null || warning.getWarningReferences().isEmpty()) {
            return;
        }
        for (WarningReference ref : warning.getWarningReferences()) {
            if (ref == null || ref.getWarnings() == null || ref.getWarnings().isEmpty()) {
                continue;
            }
            final String label = switch (ref.getCategory() != null ? ref.getCategory() : WarningReferenceCategoryEnum.SOURCE_REFERENCE) {
                case CANCELLATION -> "Cancels warnings";
                case REPLACEMENT -> "Replaces warnings";
                case IN_FORCE -> "In-force warnings";
                default -> "Referenced warnings";
            };
            final String refs = ref.getWarnings().stream()
                .sorted(Comparator.comparing(w -> w.getWarningNumber() != null ? w.getWarningNumber() : 0))
                .map(WarningEnglishPdfService::formatInternationalWarningNumber)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(refs)) {
                addLabeledLine(doc, regular, bold, label, refs, false);
            }
        }
    }

    private void addDocumentFooterSummary(Document doc, PdfFont regular, String sharedUrl) {
        final SolidLine footerLine = new SolidLine(0.5f);
        footerLine.setColor(new DeviceRgb(203, 213, 225));
        doc.add(new LineSeparator(footerLine).setMarginTop(12f).setMarginBottom(4f));

        final Paragraph footer = new Paragraph()
            .setFont(regular)
            .setFontSize(8.5f)
            .setFontColor(MUTED)
            .setTextAlignment(TextAlignment.CENTER)
            .setMultipliedLeading(1.2f)
            .add(sharedUrl + "\n")
            .add("PISAC - Aquatic Safety Information Platform (SHOMAR Venezuela)\n")
            .add("Generated on " + UTC_GENERATED_FMT.format(Instant.now()));
        doc.add(footer);
    }

    private static void addLabeledLine(
        Document doc,
        PdfFont regular,
        PdfFont bold,
        String label,
        String value,
        boolean boldValue
    ) {
        doc.add(new Paragraph()
            .setFontSize(9.5f)
            .setMarginTop(1f)
            .setMarginBottom(2f)
            .add(new Text(label + " : ").setFont(bold))
            .add(new Text(StringUtils.defaultString(value)).setFont(boldValue ? bold : regular)));
    }

    private static String formatGeneralAreaAndLocalitiesEn(Warning warning) {
        final List<String> segments = new ArrayList<>();
        if (warning.getGeneralAreas() != null) {
            final String areas = warning.getGeneralAreas().stream()
                .map(GeneralArea::getInternationalName)
                .map(name -> StringUtils.trimToNull(name))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(areas)) {
                segments.add(areas);
            } else {
                final String fallbackEs = warning.getGeneralAreas().stream()
                    .map(GeneralArea::getName)
                    .filter(StringUtils::isNotBlank)
                    .collect(Collectors.joining(", "));
                if (StringUtils.isNotBlank(fallbackEs)) {
                    segments.add(fallbackEs);
                }
            }
        }
        if (warning.getLocalities() != null && !warning.getLocalities().isEmpty()) {
            final String locs = warning.getLocalities().stream()
                .map(l -> StringUtils.defaultIfBlank(l.getInternationalName(), l.getName()))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));
            if (StringUtils.isNotBlank(locs)) {
                segments.add(locs);
            }
        }
        return String.join(" - ", segments);
    }

    private String translateGeneralHazardEn(String enumName) {
        if (translationsRegistry != null) {
            try {
                final String translated = translationsRegistry.getWarningHazardTypeGeneralByEnumNameAndLang(enumName, "en");
                if (StringUtils.isNotBlank(translated)) {
                    return translated;
                }
            } catch (Exception ignored) {
                // Fallback a formato legible del identificador en ingles
            }
        }
        return humanizeEnum(enumName);
    }

    private String translateHazardDetailEn(String enumName) {
        if (translationsRegistry != null) {
            try {
                final String translated = translationsRegistry.getWarningHazardTypeDetailsByEnumNameAndLang(enumName, "en");
                if (StringUtils.isNotBlank(translated)) {
                    return translated;
                }
            } catch (Exception ignored) {
                // Fallback a formato legible del identificador en ingles
            }
        }
        return humanizeEnum(enumName);
    }

    private static String humanizeEnum(String enumName) {
        if (StringUtils.isBlank(enumName)) {
            return "";
        }
        final String lower = enumName.replace('_', ' ').toLowerCase(Locale.ENGLISH);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    static String extractEnglishInformationText(FeaturePart part) {
        if (part == null || part.getInformation() == null || part.getInformation().isEmpty()) {
            return "";
        }
        String candidate = part.getInformation().stream()
            .filter(lt -> lt != null && "en".equalsIgnoreCase(lt.getLanguage()) && StringUtils.isNotBlank(lt.getText()))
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
        return htmlToPlainTextPreservingBreaks(candidate);
    }

    static String htmlToPlainTextPreservingBreaks(String rawHtml) {
        if (StringUtils.isBlank(rawHtml)) {
            return "";
        }
        final org.jsoup.nodes.Document parsed = Jsoup.parseBodyFragment(rawHtml);
        final StringBuilder out = new StringBuilder();
        appendDomText(parsed.body(), out);
        return out.toString().replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static void appendDomText(Node node, StringBuilder out) {
        for (Node child : node.childNodes()) {
            if (child instanceof TextNode textNode) {
                out.append(textNode.text());
            } else if (child instanceof Element el) {
                final String tag = el.tagName();
                if ("br".equalsIgnoreCase(tag)) {
                    out.append('\n');
                    continue;
                }
                if ("li".equalsIgnoreCase(tag)) {
                    out.append("\n- ");
                }
                appendDomText(el, out);
                if ("p".equalsIgnoreCase(tag) || "div".equalsIgnoreCase(tag) || "li".equalsIgnoreCase(tag)) {
                    out.append('\n');
                }
            }
        }
    }

    private static String formatDateRangesEn(Collection<FixedDateRange> ranges) {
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
                sb.append("From ").append(DATE_FMT.format(r.getDateStart()));
                if (r.getTimeOfDayStart() != null) {
                    sb.append(' ').append(r.getTimeOfDayStart());
                }
            }
            if (r.getDateEnd() != null) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append("to ").append(DATE_FMT.format(r.getDateEnd()));
                if (r.getTimeOfDayEnd() != null) {
                    sb.append(' ').append(r.getTimeOfDayEnd());
                }
            }
            if (StringUtils.isNotBlank(r.getTimezone())) {
                sb.append(" (").append(r.getTimezone()).append(')');
            }
            formatted.add(sb.toString());
        }
        return String.join("; ", formatted);
    }

    private static String formatPartCoordinatesEn(FeaturePart part) {
        if (part == null || part.getGeometries() == null || part.getGeometries().isEmpty()) {
            return "";
        }
        final List<String> groups = new ArrayList<>();
        for (Feature f : part.getGeometries()) {
            if (f == null || f.getGeometry() == null || f.getGeometry().isEmpty()) {
                continue;
            }
            final Geometry g = f.getGeometry();
            if (g instanceof org.locationtech.jts.geom.Point pt) {
                groups.add(formatCoordDdm(pt.getCoordinate()));
            } else if (g instanceof LineString ls) {
                final List<String> pts = new ArrayList<>();
                for (Coordinate c : ls.getCoordinates()) {
                    pts.add(formatCoordDdm(c));
                }
                groups.add(String.join(" - ", pts));
            } else if (g instanceof Polygon poly) {
                final Coordinate[] ring = poly.getExteriorRing().getCoordinates();
                final int vertexCount = ring.length > 1 ? ring.length - 1 : ring.length;
                if (vertexCount <= 10) {
                    final List<String> pts = new ArrayList<>(vertexCount);
                    for (int i = 0; i < vertexCount; i++) {
                        pts.add(formatCoordDdm(ring[i]));
                    }
                    groups.add(String.join(", ", pts));
                } else {
                    groups.add("Center: " + formatCoordDdm(poly.getCentroid().getCoordinate()));
                }
            } else {
                groups.add("Center: " + formatCoordDdm(g.getCentroid().getCoordinate()));
            }
        }
        return String.join(" ; ", groups);
    }

    static String formatCoordDdm(Coordinate c) {
        final double[] lonLat = toWgs84LonLat(c.x, c.y);
        final double lon = lonLat[0];
        final double lat = lonLat[1];
        return formatSingleAxisDdm(lat, 2, lat >= 0 ? 'N' : 'S')
            + " "
            + formatSingleAxisDdm(lon, 3, lon >= 0 ? 'E' : 'W');
    }

    private static String formatSingleAxisDdm(double decimalDeg, int degDigits, char hemisphere) {
        final double abs = Math.abs(decimalDeg);
        int deg = (int) Math.floor(abs);
        double min = (abs - deg) * 60.0;
        if (min >= 59.995) {
            min = 0.0;
            deg += 1;
        }
        final String degFmt = "%0" + degDigits + "d";
        return String.format(Locale.ENGLISH, degFmt + "-%05.2f%c", deg, min, hemisphere);
    }

    private static double[] toWgs84LonLat(double x, double y) {
        if (Math.abs(x) <= 180.0 && Math.abs(y) <= 90.0) {
            return new double[]{x, y};
        }
        final double lon = Math.toDegrees(x / EARTH_RADIUS_M);
        final double lat = Math.toDegrees(2.0 * Math.atan(Math.exp(y / EARTH_RADIUS_M)) - (Math.PI / 2.0));
        return new double[]{lon, lat};
    }

    private static double[] toMercator3857(double x, double y) {
        if (Math.abs(x) > 180.0 || Math.abs(y) > 90.0) {
            return new double[]{x, y};
        }
        final double clampedLat = Math.max(-85.05112878, Math.min(85.05112878, y));
        final double mx = Math.toRadians(x) * EARTH_RADIUS_M;
        final double my = Math.log(Math.tan((Math.PI / 4.0) + (Math.toRadians(clampedLat) / 2.0))) * EARTH_RADIUS_M;
        return new double[]{mx, my};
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
                    double[] m = toMercator3857(coord.x, coord.y);
                    coord.x = m[0];
                    coord.y = m[1];
                });
                clone.geometryChanged();
            }
            target.add(clone);
        }
    }

    private byte[] renderMapPng(List<Geometry> geometries3857) throws IOException {
        final Envelope totalEnv = new Envelope();
        for (Geometry g : geometries3857) {
            totalEnv.expandToInclude(g.getEnvelopeInternal());
        }
        final double[] rawExtent3857 = new double[]{
            totalEnv.getMinX(), totalEnv.getMinY(), totalEnv.getMaxX(), totalEnv.getMaxY()
        };

        final ResolvedWmsCanvas resolved = resolveWmsCanvasAndFrame(rawExtent3857);
        final double[] bbox = resolved.bbox3857();
        final boolean hasWmsBase = resolved.image() != null;
        final BufferedImage canvas = new BufferedImage(MAP_WIDTH_PX, MAP_HEIGHT_PX, BufferedImage.TYPE_INT_ARGB);

        final Graphics2D g2 = canvas.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            if (hasWmsBase) {
                // PISAC: rellenar fondo marino #E3F4FA bajo la carta transparente (sin marco azul exterior)
                g2.setColor(WATER_BG_AWT);
                g2.fillRect(0, 0, MAP_WIDTH_PX, MAP_HEIGHT_PX);
                g2.drawImage(resolved.image(), 0, 0, MAP_WIDTH_PX, MAP_HEIGHT_PX, null);
            } else {
                drawSchematicMarineBackground(g2, bbox);
            }
            drawVectorGeometries(g2, geometries3857, bbox);
        } finally {
            g2.dispose();
        }

        final ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        ImageIO.write(canvas, "png", out);
        return out.toByteArray();
    }

    private ResolvedWmsCanvas resolveWmsCanvasAndFrame(double[] rawExtent3857) {
        List<Number[]> bandExtents = List.of();
        if (wmsFetchEnabled && cartographyService != null) {
            try {
                final List<Number[]> fetched = cartographyService.getBandExtents();
                if (fetched != null) {
                    bandExtents = fetched;
                }
            } catch (Exception | LinkageError | InternalError ex) {
                log.debug("Indice de cobertura por banda no disponible para PDF: {}", ex.getMessage());
            }
        }

        final PdfBandFrame initialFrame = PdfCartographyFrameResolver.resolveSingleBandPdfFrame(
            rawExtent3857, MAP_WIDTH_PX, MAP_HEIGHT_PX, WMS_DPI, bandExtents, 6
        );

        if (!wmsFetchEnabled || cartographyProperties == null
            || StringUtils.isBlank(cartographyProperties.getGeoserverUrl())) {
            return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
        }

        try {
            final URI baseUri = URI.create(cartographyProperties.getGeoserverUrl().trim());
            if (!isAllowedLocalGeoserverUri(baseUri)) {
                return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
            }
            final String workspace = StringUtils.defaultIfBlank(cartographyProperties.getGeoserverWorkspace(), "pisac_shn");
            final String layerGroup = StringUtils.defaultIfBlank(
                cartographyProperties.getGeoserverPdfLayerGroup(), "cartografia_ve_pdf"
            );

            // PISAC: iterar desde la banda mas detallada hacia abajo; si la imagen cae en el margen transparente (collar > 3 %),
            // descender a la banda inferior inmediata recalculando escala y bbox3857 (alineado con fetchBestSingleBandPdfImage).
            BufferedImage bestBandImage = null;
            double[] bestBandBbox = initialFrame.bbox3857();
            double bestEmptyRatio = Double.POSITIVE_INFINITY;

            if (!bandExtents.isEmpty()) {
                int maxBand = 6;
                while (maxBand >= 2) {
                    final PdfBandFrame frame = (maxBand == 6)
                        ? initialFrame
                        : PdfCartographyFrameResolver.resolveSingleBandPdfFrame(
                            rawExtent3857, MAP_WIDTH_PX, MAP_HEIGHT_PX, WMS_DPI, bandExtents, maxBand
                        );
                    if (frame.band() == null || frame.band() > maxBand) {
                        break;
                    }
                    final String bandLayer = workspace + ":banda" + frame.band();
                    final BufferedImage bandImg = executeWmsGetMap(
                        baseUri, workspace, bandLayer, WMS_SINGLE_BAND_STYLE, frame.bbox3857()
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

            final BufferedImage groupImg = executeWmsGetMap(
                baseUri, workspace, workspace + ":" + layerGroup, WMS_GROUP_DEFAULT_STYLE, initialFrame.bbox3857()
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
            log.debug("WMS local no disponible para PDF en ingles (se usa lienzo esquematico): {}", ex.getMessage());
            return new ResolvedWmsCanvas(null, initialFrame.bbox3857());
        }
    }

    static URI buildWmsGetMapUri(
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
            + "&WIDTH=" + MAP_WIDTH_PX + "&HEIGHT=" + MAP_HEIGHT_PX
            + "&FORMAT_OPTIONS=dpi%3A" + WMS_DPI
            + "&BBOX=" + URLEncoder.encode(bboxStr, StandardCharsets.UTF_8);
        return URI.create(base + "/" + workspace + "/wms?" + query);
    }

    private static BufferedImage executeWmsGetMap(
        URI baseUri,
        String workspace,
        String layersParam,
        String stylesParam,
        double[] bbox
    ) throws IOException {
        final URI wmsUri = buildWmsGetMapUri(baseUri, workspace, layersParam, stylesParam, bbox);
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

    static boolean isAllowedLocalGeoserverUri(URI uri) {
        if (uri == null) {
            return false;
        }
        final String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        return isAllowedLocalGeoserverHost(uri.getHost());
    }

    private static boolean isAllowedLocalGeoserverHost(String host) {
        if (StringUtils.isBlank(host)) {
            return false;
        }
        final String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower) || "127.0.0.1".equals(lower) || "::1".equals(lower)
            || "[::1]".equals(lower) || "geoserver".equals(lower) || "geoserver_local".equals(lower);
    }

    private static void drawSchematicMarineBackground(Graphics2D g2, double[] bbox) {
        g2.setColor(WATER_BG_AWT);
        g2.fillRect(0, 0, MAP_WIDTH_PX, MAP_HEIGHT_PX);

        g2.setColor(new java.awt.Color(186, 214, 232));
        g2.setStroke(new BasicStroke(1f));
        for (int i = 1; i < 4; i++) {
            final int x = (MAP_WIDTH_PX * i) / 4;
            final int y = (MAP_HEIGHT_PX * i) / 4;
            g2.drawLine(x, 0, x, MAP_HEIGHT_PX);
            g2.drawLine(0, y, MAP_WIDTH_PX, y);
        }

        final double[] sw = toWgs84LonLat(bbox[0], bbox[1]);
        final double[] ne = toWgs84LonLat(bbox[2], bbox[3]);
        g2.setColor(new java.awt.Color(37, 55, 70));
        g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
        g2.drawString(formatCoordDdm(new Coordinate(ne[0], ne[1])), MAP_WIDTH_PX - 235, 26);
        g2.drawString(formatCoordDdm(new Coordinate(sw[0], sw[1])), 14, MAP_HEIGHT_PX - 14);
    }

    private static void drawVectorGeometries(Graphics2D g2, List<Geometry> geometries3857, double[] bbox) {
        final java.awt.Color strokeColor = new java.awt.Color(217, 38, 38);
        final java.awt.Color fillColor = new java.awt.Color(217, 38, 38, 64);

        for (Geometry geom : geometries3857) {
            drawSingleGeometry(g2, geom, bbox, strokeColor, fillColor);
        }
    }

    private static void drawSingleGeometry(
        Graphics2D g2,
        Geometry geom,
        double[] bbox,
        java.awt.Color strokeColor,
        java.awt.Color fillColor
    ) {
        if (geom instanceof org.locationtech.jts.geom.Point pt) {
            final int[] px = toPixel(pt.getX(), pt.getY(), bbox);
            g2.setColor(java.awt.Color.WHITE);
            g2.fillOval(px[0] - 11, px[1] - 11, 22, 22);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(3.5f));
            g2.drawOval(px[0] - 11, px[1] - 11, 22, 22);
            g2.fillOval(px[0] - 5, px[1] - 5, 10, 10);
        } else if (geom instanceof MultiPoint mp) {
            for (int i = 0; i < mp.getNumGeometries(); i++) {
                drawSingleGeometry(g2, mp.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        } else if (geom instanceof LineString ls) {
            final Path2D path = buildPath(ls.getCoordinates(), bbox, false);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(path);
        } else if (geom instanceof MultiLineString mls) {
            for (int i = 0; i < mls.getNumGeometries(); i++) {
                drawSingleGeometry(g2, mls.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        } else if (geom instanceof Polygon poly) {
            final Path2D extPath = buildPath(poly.getExteriorRing().getCoordinates(), bbox, true);
            g2.setColor(fillColor);
            g2.fill(extPath);
            g2.setColor(strokeColor);
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(extPath);
        } else if (geom instanceof MultiPolygon mpoly) {
            for (int i = 0; i < mpoly.getNumGeometries(); i++) {
                drawSingleGeometry(g2, mpoly.getGeometryN(i), bbox, strokeColor, fillColor);
            }
        }
    }

    private static Path2D buildPath(Coordinate[] coords, double[] bbox, boolean close) {
        final Path2D path = new Path2D.Double();
        for (int i = 0; i < coords.length; i++) {
            final int[] px = toPixel(coords[i].x, coords[i].y, bbox);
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

    private static int[] toPixel(double mx, double my, double[] bbox) {
        final double nx = (mx - bbox[0]) / (bbox[2] - bbox[0]);
        final double ny = (bbox[3] - my) / (bbox[3] - bbox[1]);
        return new int[]{
            (int) Math.round(nx * MAP_WIDTH_PX),
            (int) Math.round(ny * MAP_HEIGHT_PX)
        };
    }

    static byte[] loadLogoBytes() {
        if (logoLoaded) {
            return cachedLogoBytes;
        }
        synchronized (WarningEnglishPdfService.class) {
            if (logoLoaded) {
                return cachedLogoBytes;
            }
            byte[] loaded = null;
            final ClassPathResource resource = new ClassPathResource(PDF_LOGO_CLASSPATH);
            if (resource.exists()) {
                try (InputStream in = resource.getInputStream()) {
                    loaded = in.readAllBytes();
                } catch (IOException ignored) {
                    loaded = null;
                }
            }
            cachedLogoBytes = loaded;
            logoLoaded = true;
            return cachedLogoBytes;
        }
    }

    private static String sanitizeFilenameToken(String raw) {
        if (StringUtils.isBlank(raw)) {
            return "WARNING";
        }
        final String cleaned = raw.trim()
            .replaceAll("[^A-Za-z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
        return StringUtils.defaultIfBlank(cleaned, "WARNING");
    }
}
