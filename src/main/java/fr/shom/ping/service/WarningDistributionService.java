package fr.shom.ping.service;

import fr.shom.ping.WarningDistributionAsyncConfig.DistributionMailDispatcher;
import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.WarningDistributionEvent;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.model.enums.DistributionEventType;
import fr.shom.ping.service.SmtpEmailService.EmailAttachment;
import fr.shom.ping.service.WarningDistributionHydratorService.DistributionSnapshot;
import fr.shom.ping.utils.SerieS124Eligibility;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// PISAC (spec-009 §5): despachador automatico post-commit de adjuntos PDF y S-124 (.ZIP) en ingles
@Service
@RequiredArgsConstructor
@Slf4j
public class WarningDistributionService {

    public static final String PDF_MIME = "application/pdf";
    public static final String ZIP_MIME = "application/zip";

    private static final DateTimeFormatter UTC_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private record LoadedS124Package(String filename, byte[] bytes) {}

    private final DistributionMailDispatcher distributionMailDispatcher;
    private final WarningDistributionHydratorService hydratorService;
    private final WarningEnglishPdfService englishPdfService;
    private final S124ExchangeSetLocator s124ExchangeSetLocator;
    private final SmtpEmailService smtpEmailService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWarningDistributionEvent(WarningDistributionEvent event) {
        if (event == null || event.warningId() == null || event.eventType() == null) {
            return;
        }
        try {
            distributionMailDispatcher.dispatch(() -> processDistributionNow(event));
        } catch (Exception ex) {
            log.error("No se pudo encolar despacho de distribucion por correo para aviso {} ({}): {}",
                event.warningId(), event.eventType(), ex.getMessage());
        }
    }

    /**
     * Ejecuta el despacho completo fuera de la transaccion original de publicacion/cancelacion.
     * Cualquier fallo en la generacion PDF o en un destinatario individual queda aislado sin impedir los demas envios.
     */
    public void processDistributionNow(WarningDistributionEvent event) {
        if (event == null || event.warningId() == null || event.eventType() == null) {
            return;
        }
        try {
            final Optional<DistributionSnapshot> snapshotOpt = hydratorService.loadSnapshot(event.warningId());
            if (snapshotOpt.isEmpty()) {
                return;
            }

            final Warning warning = snapshotOpt.get().warning();
            final List<DistributionRecipient> recipients = snapshotOpt.get().recipients();
            final boolean isCancellation = event.eventType() == DistributionEventType.CANCELLED;

            // PISAC (spec-009 M-3): lectura unica en memoria de los bytes del .ZIP antes del bucle de envios
            final LoadedS124Package englishS124Zip = loadEnglishS124ZipIfEligible(warning, isCancellation);
            final boolean s124AvailableForWarning = englishS124Zip != null;

            final boolean anyRecipientNeedsPdf = isCancellation
                || recipients.stream().anyMatch(r -> r.getDeliveryFormat().includesPdf())
                || (!s124AvailableForWarning && recipients.stream().anyMatch(r -> r.getDeliveryFormat() == DistributionDeliveryFormat.BOTH));

            byte[] pdfBytes = null;
            String pdfFilename = null;
            if (anyRecipientNeedsPdf) {
                // PISAC (spec-009 M-2): aisla fallos del PDF para no impedir el envio del .ZIP a destinatarios S124
                try {
                    pdfBytes = englishPdfService.generateEnglishBulletinPdf(warning, isCancellation);
                    pdfFilename = englishPdfService.buildAttachmentFilename(warning, isCancellation);
                } catch (Exception | LinkageError | InternalError pdfEx) {
                    log.error(
                        "Fallo generando boletin PDF en ingles para aviso {} ({}); se continua con adjuntos S-124 disponibles: {}",
                        warning.getId(),
                        event.eventType(),
                        SmtpEmailService.sanitizeErrorMessage(pdfEx.getMessage())
                    );
                }
            }

            final String subjectEn = buildEnglishSubject(warning, isCancellation);
            final String portalUrl = englishPdfService.buildWarningPortalUrl(warning);

            int sentCount = 0;
            int skippedCount = 0;
            for (DistributionRecipient recipient : recipients) {
                final List<EmailAttachment> attachments = buildAttachmentsForRecipient(
                    recipient,
                    isCancellation,
                    pdfBytes,
                    pdfFilename,
                    englishS124Zip
                );
                if (attachments.isEmpty()) {
                    skippedCount++;
                    continue;
                }

                final String bodyHtmlEn = buildEnglishEmailBody(warning, recipient, isCancellation, attachments, portalUrl);
                final EmailToSend email = EmailToSend.builder()
                    .recipients(recipient.getEmail())
                    .subject(subjectEn)
                    .body(bodyHtmlEn)
                    .build();

                try {
                    if (smtpEmailService.sendEmailWithAttachments(email, attachments, Locale.ENGLISH)) {
                        sentCount++;
                    }
                } catch (Exception recipientEx) {
                    log.error("Fallo aislado enviando distribucion del aviso {} ({}) a destinatario id={}: {}",
                        warning.getId(), event.eventType(), recipient.getId(),
                        SmtpEmailService.sanitizeErrorMessage(recipientEx.getMessage()));
                }
            }

            log.info("Distribucion automatica completada para aviso {} ({}): enviados={}/{}, omitidos={}",
                warning.getId(), event.eventType(), sentCount, recipients.size(), skippedCount);
        } catch (Exception ex) {
            log.error("Error procesando distribucion automatica del aviso {} ({}): {}",
                event.warningId(), event.eventType(), SmtpEmailService.sanitizeErrorMessage(ex.getMessage()));
        }
    }

    private LoadedS124Package loadEnglishS124ZipIfEligible(Warning warning, boolean isCancellation) {
        // D-2: en CANCELLED jamas se adjunta el .ZIP previo de cuando estaba PUBLISHED
        if (isCancellation || !SerieS124Eligibility.isEnglishS124Capable(warning)) {
            return null;
        }
        try {
            final Path zipPath = s124ExchangeSetLocator.getDownloadZip(warning);
            if (zipPath != null && Files.isRegularFile(zipPath)) {
                final byte[] zipBytes = Files.readAllBytes(zipPath);
                if (zipBytes.length > 0) {
                    return new LoadedS124Package(zipPath.getFileName().toString(), zipBytes);
                }
            }
            log.error("Paquete S-124 en ingles no encontrado en disco para aviso publicado {}", warning.getId());
            return null;
        } catch (Exception ex) {
            log.error("Error leyendo paquete S-124 en ingles para aviso {}: {}", warning.getId(), ex.getMessage());
            return null;
        }
    }

    private static List<EmailAttachment> buildAttachmentsForRecipient(
        DistributionRecipient recipient,
        boolean isCancellation,
        byte[] pdfBytes,
        String pdfFilename,
        LoadedS124Package englishS124Zip
    ) {
        final List<EmailAttachment> list = new ArrayList<>(2);

        // D-2: en CANCELLED todos los destinatarios activos de la serie reciben el Boletin PDF de Cancelacion en ingles
        if (isCancellation) {
            if (pdfBytes != null && pdfFilename != null) {
                list.add(new EmailAttachment(pdfFilename, new ByteArrayResource(pdfBytes), PDF_MIME));
            }
            return list;
        }

        final DistributionDeliveryFormat format = recipient.getDeliveryFormat();
        if (format.includesPdf() && pdfBytes != null && pdfFilename != null) {
            list.add(new EmailAttachment(pdfFilename, new ByteArrayResource(pdfBytes), PDF_MIME));
        }
        if (format.includesS124() && englishS124Zip != null) {
            list.add(new EmailAttachment(
                englishS124Zip.filename(),
                new ByteArrayResource(englishS124Zip.bytes()),
                ZIP_MIME
            ));
        }
        return list;
    }

    static String buildEnglishSubject(Warning warning, boolean isCancellation) {
        final String intlNumber = WarningEnglishPdfService.formatInternationalWarningNumber(warning);
        if (isCancellation) {
            return "[PISAC - SHOMAR Venezuela] CANCELLED: " + intlNumber;
        }
        return "[PISAC - SHOMAR Venezuela] Published: " + intlNumber;
    }

    static String buildEnglishEmailBody(
        Warning warning,
        DistributionRecipient recipient,
        boolean isCancellation,
        List<EmailAttachment> attachments,
        String portalUrl
    ) {
        final String safeRecipientName = StringEscapeUtils.escapeHtml4(
            StringUtils.defaultIfBlank(recipient.getName(), "Maritime Authority")
        );
        final String safeIntlNumber = StringEscapeUtils.escapeHtml4(
            WarningEnglishPdfService.formatInternationalWarningNumber(warning)
        );
        final String seriesEn = warning.getSerie() != null
            ? StringUtils.defaultIfBlank(warning.getSerie().getInternationalName(), warning.getSerie().getName())
            : StringUtils.defaultString(warning.getNameOfSeries());
        final String safeSeriesEn = StringEscapeUtils.escapeHtml4(seriesEn);

        final StringBuilder html = new StringBuilder(2048);
        html.append("<p>Dear <strong>").append(safeRecipientName).append("</strong>,</p>");

        if (isCancellation) {
            html.append("<p>Please be advised that the following maritime safety broadcast issued by ")
                .append("<strong>SHOMAR Venezuela</strong> has been officially <strong>CANCELLED</strong> ")
                .append("and is no longer in force:</p>");
        } else {
            html.append("<p>Please find attached the official English maritime safety broadcast ")
                .append("published and currently <strong>in force</strong> by <strong>SHOMAR Venezuela</strong>:</p>");
        }

        html.append("<ul>")
            .append("<li><strong>Identifier:</strong> ").append(safeIntlNumber).append("</li>")
            .append("<li><strong>Series:</strong> ").append(safeSeriesEn).append("</li>")
            .append("<li><strong>Status:</strong> ").append(isCancellation ? "Cancelled" : "In force").append("</li>");

        if (warning.getPublicationTime() != null) {
            html.append("<li><strong>Published (UTC):</strong> ")
                .append(StringEscapeUtils.escapeHtml4(UTC_FMT.format(warning.getPublicationTime())))
                .append("</li>");
        }
        if (isCancellation && warning.getCancellationDate() != null) {
            html.append("<li><strong>Cancelled (UTC):</strong> ")
                .append(StringEscapeUtils.escapeHtml4(UTC_FMT.format(warning.getCancellationDate())))
                .append("</li>");
        }

        final String attachedSummary = attachments.stream()
            .map(a -> StringEscapeUtils.escapeHtml4(a.filename()))
            .reduce((a, b) -> a + ", " + b)
            .orElse("");
        if (StringUtils.isNotBlank(attachedSummary)) {
            html.append("<li><strong>Attached file(s):</strong> ").append(attachedSummary).append("</li>");
        }
        html.append("</ul>");

        final String summaryExcerptEn = extractFirstEnglishSummary(warning);
        if (StringUtils.isNotBlank(summaryExcerptEn)) {
            html.append("<blockquote><p><strong>Summary (EN):</strong><br>")
                .append(StringEscapeUtils.escapeHtml4(summaryExcerptEn).replace("\n", "<br>"))
                .append("</p></blockquote>");
        }

        if (StringUtils.isNotBlank(portalUrl)) {
            final String safeUrl = StringEscapeUtils.escapeHtml4(portalUrl);
            html.append("<p>Online bulletin reference: <a href=\"").append(safeUrl).append("\">")
                .append(safeUrl).append("</a></p>");
        }
        return html.toString();
    }

    private static String extractFirstEnglishSummary(Warning warning) {
        if (warning.getFeatureParts() == null || warning.getFeatureParts().isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (FeaturePart part : warning.getFeatureParts()) {
            final String text = WarningEnglishPdfService.extractEnglishInformationText(part);
            if (StringUtils.isNotBlank(text)) {
                if (!sb.isEmpty()) {
                    sb.append("\n\n");
                }
                sb.append(text);
            }
        }
        return StringUtils.abbreviate(sb.toString(), 900);
    }
}
