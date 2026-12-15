package fr.shom.ping.service;

import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.service.email.PisacEmailTemplate;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class SmtpEmailServiceAttachmentTest {

    private record CapturedPart(String contentType, String disposition, String fileName, String contentId, byte[] bytes) {
    }

    @Test
    void sendEmailWithAttachmentEmbedsShomarHtmlInlineLogoAndPdfAttachment() throws Exception {
        PisacEmailTemplate template = new PisacEmailTemplate();
        AtomicReference<MimeMessage> capturedMessage = new AtomicReference<>();

        JavaMailSenderImpl fakeMailSender = new JavaMailSenderImpl() {
            @Override
            public MimeMessage createMimeMessage() {
                return new MimeMessage(Session.getInstance(new Properties()));
            }

            @Override
            public void send(MimeMessage mimeMessage) {
                capturedMessage.set(mimeMessage);
            }
        };

        SmtpEmailService service = new SmtpEmailService(template) {
            @Override
            JavaMailSenderImpl createMailSender() {
                return fakeMailSender;
            }
        };
        ReflectionTestUtils.setField(service, "smtpFrom", "shn_pisac@shn.gob.ve");
        ReflectionTestUtils.setField(service, "smtpFromDisplayName", "PISAC - SHOMAR Venezuela");

        ClassPathResource manualResource = new ClassPathResource("manual/manual-usuario-institucional-pisac.pdf");
        assertThat(manualResource.exists()).isTrue();

        EmailToSend email = EmailToSend.builder()
            .recipients("operador.ochina@ochina.gob.ve")
            .subject("PISAC: Manual de Usuario Institucional")
            .body("<p>Bienvenido a <strong>PISAC</strong>. Adjuntamos el manual operativo para su organismo.</p>")
            .build();

        boolean sent = service.sendEmailWithAttachment(
            email,
            "Manual_Usuario_Institucional_PISAC_SHOMAR.pdf",
            manualResource,
            "application/pdf"
        );

        assertThat(sent).isTrue();
        assertThat(capturedMessage.get()).isNotNull();

        ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
        capturedMessage.get().writeTo(rawOut);
        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(rawOut.toByteArray()));

        assertThat(parsed.getSubject()).isEqualTo("PISAC: Manual de Usuario Institucional");
        assertThat(parsed.getHeader("Auto-Submitted")).containsExactly("auto-generated");

        List<CapturedPart> parts = new ArrayList<>();
        collectParts(parsed, parts);

        // 1. Parte HTML renderizada con PisacEmailTemplate (marca SHOMAR + referencia cid:pisac-logo)
        CapturedPart htmlPart = parts.stream()
            .filter(p -> p.contentType() != null && p.contentType().toLowerCase().startsWith("text/html"))
            .findFirst()
            .orElseThrow();
        String htmlText = new String(htmlPart.bytes(), StandardCharsets.UTF_8);
        assertThat(htmlText)
            .contains("SHOMAR")
            .contains("cid:" + PisacEmailTemplate.LOGO_CID)
            .contains("Bienvenido a <strong>PISAC</strong>");

        // 2. Logo institucional embebido en línea (cid:pisac-logo)
        CapturedPart logoPart = parts.stream()
            .filter(p -> p.contentId() != null && p.contentId().contains(PisacEmailTemplate.LOGO_CID))
            .findFirst()
            .orElseThrow();
        assertThat(logoPart.contentType().toLowerCase()).startsWith("image/png");
        assertThat(logoPart.bytes()).isNotEmpty();

        // 3. Adjunto PDF del manual institucional con cabecera %PDF-
        CapturedPart pdfPart = parts.stream()
            .filter(p -> "Manual_Usuario_Institucional_PISAC_SHOMAR.pdf".equals(p.fileName()))
            .findFirst()
            .orElseThrow();
        assertThat(pdfPart.disposition()).isEqualToIgnoringCase(Part.ATTACHMENT);
        assertThat(pdfPart.contentType().toLowerCase()).startsWith("application/pdf");
        assertThat(new String(pdfPart.bytes(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(pdfPart.bytes().length).isGreaterThan(100_000);
    }

    @Test
    void sendEmailWithAttachmentReturnsFalseOnMissingResourceInvalidRecipientOrSmtpFailure() {
        PisacEmailTemplate template = new PisacEmailTemplate();
        JavaMailSenderImpl failingSender = new JavaMailSenderImpl() {
            @Override
            public MimeMessage createMimeMessage() {
                return new MimeMessage(Session.getInstance(new Properties()));
            }

            @Override
            public void send(MimeMessage mimeMessage) {
                throw new MailSendException("Simulated SMTP outage");
            }
        };

        SmtpEmailService service = new SmtpEmailService(template) {
            @Override
            JavaMailSenderImpl createMailSender() {
                return failingSender;
            }
        };
        ReflectionTestUtils.setField(service, "smtpFrom", "shn_pisac@shn.gob.ve");

        ByteArrayResource dummyPdf = new ByteArrayResource("%PDF-1.4".getBytes(StandardCharsets.US_ASCII));

        // Recurso inexistente / nulo
        assertThat(service.sendEmailWithAttachment(
            EmailToSend.builder().recipients("user@inea.gob.ve").subject("Test").body("Body").build(),
            "manual.pdf",
            new ClassPathResource("manual/does-not-exist.pdf"),
            "application/pdf"
        )).isFalse();

        // Destinatario inválido
        assertThat(service.sendEmailWithAttachment(
            EmailToSend.builder().recipients("not-an-email").subject("Test").body("Body").build(),
            "manual.pdf",
            dummyPdf,
            "application/pdf"
        )).isFalse();

        // Fallo de transporte SMTP devuelve false para permitir reintento posterior
        assertThat(service.sendEmailWithAttachment(
            EmailToSend.builder().recipients("user@inea.gob.ve").subject("Test").body("Body").build(),
            "manual.pdf",
            dummyPdf,
            "application/pdf"
        )).isFalse();
    }

    private static void collectParts(Part part, List<CapturedPart> out) throws Exception {
        Object content = part.getContent();
        if (content instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bodyPart = multipart.getBodyPart(i);
                collectParts(bodyPart, out);
            }
            return;
        }
        String[] cidHeader = part.getHeader("Content-ID");
        String cid = (cidHeader != null && cidHeader.length > 0) ? cidHeader[0] : null;
        byte[] bytes = part.getInputStream().readAllBytes();
        out.add(new CapturedPart(part.getContentType(), part.getDisposition(), part.getFileName(), cid, bytes));
    }
}
