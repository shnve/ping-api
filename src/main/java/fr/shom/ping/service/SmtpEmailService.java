package fr.shom.ping.service;

import fr.shom.ping.model.EmailToSend;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import fr.shom.ping.service.email.PisacEmailTemplate;
import lombok.RequiredArgsConstructor;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.validator.routines.EmailValidator;

import static fr.shom.ping.service.EmailNotificationService.INSTITUTIONAL_HEADER_HTML;
import static fr.shom.ping.service.EmailNotificationService.INSTITUTIONAL_SIGNATURE_HTML;

@Service
@Slf4j
@RequiredArgsConstructor
public class SmtpEmailService {

    private final PisacEmailTemplate emailTemplate;

    @Value("${SMTP_HOST:mail.shn.gob.ve}")
    private String smtpHost;

    @Value("${SMTP_PORT:465}")
    private int smtpPort;

    @Value("${SMTP_SECURITY:ssl}")
    private String smtpSecurity;

    @Value("${SMTP_USER:}")
    private String smtpUser;

    @Value("${SMTP_PASSWORD:}")
    private String smtpPassword;

    @Value("${SMTP_FROM:shn_pisac@shn.gob.ve}")
    private String smtpFrom;

    @Value("${SMTP_FROM_DISPLAY_NAME:PISAC - SHOMAR Venezuela}")
    private String smtpFromDisplayName;

    // PISAC (spec-002 V11-12): reintentos exponenciales (1 s -> 2 s -> 4 s) solo ante fallos transitorios del SMTP
    static final int MAX_SEND_ATTEMPTS = 4;
    static final int SMTP_TIMEOUT_MS = 10000;
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[A-Za-z0-9._%+-]+@([A-Za-z0-9.-]+)");

    /** Costura de pruebas: permite sustituir el remitente real por un doble. */
    @FunctionalInterface
    interface MailSenderFactory {
        JavaMailSenderImpl create();
    }

    private MailSenderFactory mailSenderFactory = this::createMailSender;
    private long retryInitialIntervalMs = 1000L;

    void setMailSenderFactory(MailSenderFactory mailSenderFactory) {
        this.mailSenderFactory = mailSenderFactory;
    }

    void setRetryInitialIntervalMs(long retryInitialIntervalMs) {
        this.retryInitialIntervalMs = retryInitialIntervalMs;
    }

    public void sendEmail(EmailToSend emailToSend) {
        if (emailToSend == null || StringUtils.isBlank(emailToSend.getRecipients())) {
            log.warn("No se puede enviar correo: destinatario vacío");
            return;
        }

        // PISAC (F5.3.7): solo direcciones válidas (evita inyección de cabeceras o destinatarios malformados)
        final String[] recipients = Arrays.stream(emailToSend.getRecipients().split("[,;]"))
            .map(String::trim)
            .filter(StringUtils::isNotBlank)
            .filter(address -> {
                final boolean valid = EmailValidator.getInstance().isValid(address);
                if (!valid) {
                    log.warn("Destinatario de correo descartado por formato inválido: '{}'", address);
                }
                return valid;
            })
            .toArray(String[]::new);

        if (recipients.length == 0) {
            log.warn("No se encontraron destinatarios válidos en '{}'", emailToSend.getRecipients());
            return;
        }

        // Asunto: texto plano en una sola línea (los servicios lo pasan por el saneador HTML, que codifica entidades)
        final String subject = StringUtils.normalizeSpace(StringEscapeUtils.unescapeHtml4(
            StringUtils.defaultIfBlank(emailToSend.getSubject(), "Notificación PISAC")));

        try {
            JavaMailSenderImpl mailSender = mailSenderFactory.create();
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                StandardCharsets.UTF_8.name());

            if (StringUtils.isNotBlank(smtpFromDisplayName)) {
                helper.setFrom(new InternetAddress(smtpFrom, smtpFromDisplayName, StandardCharsets.UTF_8.name()));
            } else {
                helper.setFrom(smtpFrom);
            }

            helper.setTo(recipients);
            helper.setSubject(subject);
            // Correo automático: evita respuestas automáticas (fuera de oficina, etc.) hacia la cuenta no monitoreada
            mimeMessage.setHeader("Auto-Submitted", "auto-generated");
            mimeMessage.setHeader("X-Auto-Response-Suppress", "All");

            // PISAC (F5.3.7): plantilla común con logo en línea (cid:) y contenido saneado con la política de correo
            final String body = StringUtils.defaultString(emailToSend.getBody());
            if (emailTemplate.isAlreadyRendered(body)) {
                helper.setText(body, true);
            } else {
                final String safeContent = emailTemplate.sanitizeContent(stripLegacyLayout(body));
                final boolean withLogo = emailTemplate.logo().exists();
                helper.setText(emailTemplate.renderText(subject, safeContent),
                    emailTemplate.renderHtml(subject, safeContent, withLogo));
                if (withLogo) {
                    helper.addInline(PisacEmailTemplate.LOGO_CID, emailTemplate.logo(), PisacEmailTemplate.LOGO_CONTENT_TYPE);
                }
            }

            final Retry retry = Retry.of("pisac-smtp", RetryConfig.custom()
                .maxAttempts(MAX_SEND_ATTEMPTS)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(retryInitialIntervalMs, 2.0))
                .retryOnException(SmtpEmailService::isTransientFailure)
                .failAfterMaxAttempts(false)
                .build());
            retry.executeRunnable(() -> mailSender.send(mimeMessage));
            log.info("Correo SMTP enviado exitosamente a {} con asunto '{}'", Arrays.toString(recipients), subject);
        } catch (Exception ex) {
            log.error("Error al enviar correo SMTP (destinatarios: {}) con asunto '{}': {}",
                recipients.length, subject, sanitizeErrorMessage(ex.getMessage()));
        }
    }

    /**
     * Mensajes antiguos (encolados antes de F5.3.7) traen la cabecera y la firma HTML anteriores: se quitan
     * para no duplicarlas dentro de la plantilla nueva.
     */
    private String stripLegacyLayout(String body) {
        return body.replace(INSTITUTIONAL_HEADER_HTML, "").replace(INSTITUTIONAL_SIGNATURE_HTML, "");
    }

    /** Transitorio = red/conexion/tiempo agotado (se reintenta); permanente = autenticacion, direcciones o formato (no se reintenta). */
    static boolean isTransientFailure(Throwable error) {
        final List<Throwable> chain = collectCauses(error, new ArrayList<>());
        for (Throwable cause : chain) {
            if (cause instanceof MailAuthenticationException || cause instanceof AuthenticationFailedException
                || cause instanceof MailParseException || cause instanceof MailPreparationException
                || cause instanceof AddressException || cause instanceof SendFailedException) {
                return false;
            }
        }
        for (Throwable cause : chain) {
            if (cause instanceof IOException || cause instanceof MessagingException) {
                return true;
            }
        }
        return false;
    }

    /** Aplana la cadena de causas incluyendo las excepciones por mensaje de MailSendException#getFailedMessages (fallos SMTP 4xx/5xx). */
    private static List<Throwable> collectCauses(Throwable error, List<Throwable> acc) {
        for (Throwable cause = error; cause != null && acc.size() < 50; cause = cause.getCause()) {
            acc.add(cause);
            if (cause instanceof MailSendException sendException) {
                for (Exception failed : sendException.getFailedMessages().values()) {
                    collectCauses(failed, acc);
                }
            }
        }
        return acc;
    }
    /** Enmascara direcciones de correo y valores de credenciales antes de registrar el error. */
    static String sanitizeErrorMessage(String message) {
        if (message == null) {
            return "";
        }
        String masked = EMAIL_PATTERN.matcher(message).replaceAll("***@$1");
        return masked.replaceAll("(?i)(password|passwd|pwd|token|secret)\\s*[=:]\\s*\\S+", "$1=***");
    }

    private JavaMailSenderImpl buildMailSender() {
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(smtpHost);
        mailSender.setPort(smtpPort);
        mailSender.setDefaultEncoding(StandardCharsets.UTF_8.name());

        Properties props = mailSender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.connectiontimeout", String.valueOf(SMTP_TIMEOUT_MS));
        props.put("mail.smtp.timeout", String.valueOf(SMTP_TIMEOUT_MS));
        props.put("mail.smtp.writetimeout", String.valueOf(SMTP_TIMEOUT_MS));

        if (StringUtils.isNotBlank(smtpUser)) {
            mailSender.setUsername(smtpUser);
            mailSender.setPassword(smtpPassword);
            props.put("mail.smtp.auth", "true");
        } else {
            props.put("mail.smtp.auth", "false");
        }

        if ("ssl".equalsIgnoreCase(smtpSecurity) || smtpPort == 465) {
            props.put("mail.smtp.ssl.enable", "true");
            props.put("mail.smtp.ssl.trust", "*");
        } else if ("tls".equalsIgnoreCase(smtpSecurity) || "starttls".equalsIgnoreCase(smtpSecurity) || smtpPort == 587) {
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.ssl.trust", "*");
        }

        return mailSender;
    }

    // PISAC: costura package-private para pruebas unitarias de armado de MimeMessage sin conexión SMTP externa
    JavaMailSenderImpl createMailSender() {
        return buildMailSender();
    }

    public record EmailAttachment(String filename, Resource resource, String contentType) {}

    /**
     * PISAC: envía un correo institucional maquetado con {@link PisacEmailTemplate} (cabecera SHOMAR, logo en línea
     * {@code cid:pisac-logo} y versión texto plano) incluyendo un recurso adjunto (ej. manual de usuario en PDF).
     *
     * @return {@code true} únicamente si el mensaje fue entregado al servidor SMTP sin excepciones.
     */
    public boolean sendEmailWithAttachment(EmailToSend emailToSend, String attachmentFilename, Resource attachmentResource,
        String contentType) {
        if (attachmentResource == null || !attachmentResource.exists()) {
            log.error("No se puede enviar correo con adjunto: el recurso '{}' no existe", attachmentFilename);
            return false;
        }
        return sendEmailWithAttachments(
            emailToSend,
            List.of(new EmailAttachment(attachmentFilename, attachmentResource, contentType)),
            Locale.of("es")
        );
    }

    /**
     * PISAC (spec-009): envía un correo institucional con uno o varios adjuntos (PDF y/o S-124 .ZIP),
     * plantilla en el idioma solicitado y reintentos exponenciales Resilience4j ante fallos SMTP transitorios.
     */
    public boolean sendEmailWithAttachments(
        EmailToSend emailToSend,
        List<EmailAttachment> attachments,
        Locale templateLocale
    ) {
        if (emailToSend == null || StringUtils.isBlank(emailToSend.getRecipients())) {
            log.warn("No se puede enviar correo con adjuntos: destinatario vacío");
            return false;
        }
        if (attachments == null || attachments.isEmpty()) {
            log.warn("No se puede enviar correo con adjuntos: lista de adjuntos vacía");
            return false;
        }
        for (EmailAttachment att : attachments) {
            if (att == null || att.resource() == null || !att.resource().exists()) {
                log.error("No se puede enviar correo con adjuntos: el recurso '{}' no existe",
                    att != null ? att.filename() : "null");
                return false;
            }
        }

        final String[] recipients = Arrays.stream(emailToSend.getRecipients().split("[,;]"))
            .map(String::trim)
            .filter(StringUtils::isNotBlank)
            .filter(address -> {
                final boolean valid = EmailValidator.getInstance().isValid(address);
                if (!valid) {
                    log.warn("Destinatario de correo descartado por formato inválido: '{}'", address);
                }
                return valid;
            })
            .toArray(String[]::new);

        if (recipients.length == 0) {
            log.warn("No se encontraron destinatarios válidos para envío con adjuntos");
            return false;
        }

        final Locale effectiveLocale = templateLocale != null ? templateLocale : Locale.of("es");
        final String defaultSubject = "en".equalsIgnoreCase(effectiveLocale.getLanguage())
            ? "PISAC Notification"
            : "Notificación PISAC";
        final String subject = StringUtils.normalizeSpace(StringEscapeUtils.unescapeHtml4(
            StringUtils.defaultIfBlank(emailToSend.getSubject(), defaultSubject)));

        try {
            JavaMailSenderImpl mailSender = mailSenderFactory.create();
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(
                mimeMessage,
                MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                StandardCharsets.UTF_8.name()
            );

            if (StringUtils.isNotBlank(smtpFromDisplayName)) {
                helper.setFrom(new InternetAddress(smtpFrom, smtpFromDisplayName, StandardCharsets.UTF_8.name()));
            } else {
                helper.setFrom(smtpFrom);
            }

            helper.setTo(recipients);
            helper.setSubject(subject);
            mimeMessage.setHeader("Auto-Submitted", "auto-generated");
            mimeMessage.setHeader("X-Auto-Response-Suppress", "All");

            final String body = StringUtils.defaultString(emailToSend.getBody());
            if (emailTemplate.isAlreadyRendered(body)) {
                helper.setText(body, true);
            } else {
                final String safeContent = emailTemplate.sanitizeContent(stripLegacyLayout(body));
                final boolean withLogo = emailTemplate.logo().exists();
                helper.setText(
                    emailTemplate.renderText(subject, safeContent, effectiveLocale),
                    emailTemplate.renderHtml(subject, safeContent, withLogo, effectiveLocale)
                );
                if (withLogo) {
                    helper.addInline(PisacEmailTemplate.LOGO_CID, emailTemplate.logo(), PisacEmailTemplate.LOGO_CONTENT_TYPE);
                }
            }

            final List<String> attachedNames = new ArrayList<>(attachments.size());
            for (EmailAttachment att : attachments) {
                final String safeName = StringUtils.defaultIfBlank(StringUtils.trimToNull(att.filename()), "attachment.bin");
                final String safeType = StringUtils.defaultIfBlank(
                    StringUtils.trimToNull(att.contentType()), "application/octet-stream"
                );
                helper.addAttachment(safeName, att.resource(), safeType);
                attachedNames.add(safeName);
            }

            final Retry retry = Retry.of("pisac-smtp-attachments", RetryConfig.custom()
                .maxAttempts(MAX_SEND_ATTEMPTS)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(retryInitialIntervalMs, 2.0))
                .retryOnException(SmtpEmailService::isTransientFailure)
                .failAfterMaxAttempts(true)
                .build());
            retry.executeRunnable(() -> mailSender.send(mimeMessage));
            log.info("Correo SMTP con adjuntos {} enviado exitosamente ({} destinatario(s)) con asunto '{}'",
                attachedNames, recipients.length, subject);
            return true;
        } catch (Exception ex) {
            log.error("Error al enviar correo SMTP con adjuntos ({} destinatario(s)) con asunto '{}': {}",
                recipients.length, subject, sanitizeErrorMessage(ex.getMessage()));
            return false;
        }
    }
}
