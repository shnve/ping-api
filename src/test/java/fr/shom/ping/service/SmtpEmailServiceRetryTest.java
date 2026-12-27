package fr.shom.ping.service;

import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.service.email.PisacEmailTemplate;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import java.net.ConnectException;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// PISAC (spec-002 V11-12): reintentos SMTP solo ante fallos transitorios, sin red ni esperas reales
class SmtpEmailServiceRetryTest {

    private JavaMailSenderImpl sender;
    private SmtpEmailService service;

    @BeforeEach
    void setUp() {
        final PisacEmailTemplate template = mock(PisacEmailTemplate.class);
        when(template.isAlreadyRendered(any())).thenReturn(true);
        sender = mock(JavaMailSenderImpl.class);
        when(sender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        service = new SmtpEmailService(template);
        ReflectionTestUtils.setField(service, "smtpFrom", "shn_pisac@shn.gob.ve");
        ReflectionTestUtils.setField(service, "smtpFromDisplayName", "");
        service.setMailSenderFactory(() -> sender);
        service.setRetryInitialIntervalMs(1L);
    }

    private static EmailToSend email() {
        return EmailToSend.builder().recipients("destino@ejemplo.ve").subject("Prueba").body("<p>hola</p>").build();
    }

    @Test
    void retriesTransientFailuresUntilSuccess() {
        doThrow(new MailSendException("down", new ConnectException("refused")))
            .doThrow(new MailSendException("down", new ConnectException("refused")))
            .doNothing().when(sender).send(any(MimeMessage.class));

        service.sendEmail(email());

        verify(sender, times(3)).send(any(MimeMessage.class));
    }

    @Test
    void givesUpAfterFourAttemptsWithoutPropagating() {
        doThrow(new MailSendException("down", new ConnectException("refused"))).when(sender).send(any(MimeMessage.class));

        service.sendEmail(email());

        verify(sender, times(SmtpEmailService.MAX_SEND_ATTEMPTS)).send(any(MimeMessage.class));
    }

    @Test
    void doesNotRetryPermanentFailures() {
        doThrow(new MailAuthenticationException("535 auth failed")).when(sender).send(any(MimeMessage.class));

        service.sendEmail(email());

        verify(sender, times(1)).send(any(MimeMessage.class));
    }

    @Test
    void classifiesPerMessageFailuresFromFailedMessages() {
        // 4xx por mensaje: MailSendException sin causa, con el detalle en getFailedMessages()
        final MailSendException transientFailure = new MailSendException(
            Map.<Object, Exception>of("msg", new MessagingException("451 4.3.0 try again later")));
        final MailSendException permanentFailure = new MailSendException(
            Map.<Object, Exception>of("msg", new SendFailedException("550 5.1.1 user unknown")));
        assertThat(transientFailure.getCause()).isNull();
        assertThat(SmtpEmailService.isTransientFailure(transientFailure)).isTrue();
        assertThat(SmtpEmailService.isTransientFailure(permanentFailure)).isFalse();
    }

    @Test
    void retriesWhenFailureIsReportedPerMessage() {
        doThrow(new MailSendException(Map.<Object, Exception>of("msg", new MessagingException("451 try again"))))
            .doNothing().when(sender).send(any(MimeMessage.class));

        service.sendEmail(email());

        verify(sender, times(2)).send(any(MimeMessage.class));
    }

    @Test
    void classifiesFailuresAndMasksSensitiveData() {
        assertThat(SmtpEmailService.isTransientFailure(new MailSendException("x", new ConnectException()))).isTrue();
        assertThat(SmtpEmailService.isTransientFailure(new MailAuthenticationException("x"))).isFalse();
        assertThat(SmtpEmailService.isTransientFailure(new IllegalStateException("x"))).isFalse();

        final String masked = SmtpEmailService.sanitizeErrorMessage("fallo para usuario@shn.gob.ve password=Secreta123!");
        assertThat(masked).doesNotContain("usuario@").doesNotContain("Secreta123").contains("***@shn.gob.ve");
        assertThat(SmtpEmailService.sanitizeErrorMessage(null)).isEmpty();
        assertThat(SmtpEmailService.SMTP_TIMEOUT_MS).isEqualTo(10000);
    }
}
