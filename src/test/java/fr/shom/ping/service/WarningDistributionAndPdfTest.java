package fr.shom.ping.service;

import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import com.sun.net.httpserver.HttpServer;
import fr.shom.ping.PingApiTranslationsRegistry;
import fr.shom.ping.SpringAsyncConfig;
import fr.shom.ping.WarningDistributionAsyncConfig;
import fr.shom.ping.WarningDistributionAsyncConfig.DistributionMailDispatcher;
import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.DuplicateDistributionRecipientException;
import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.FixedDateRange;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.SubArea;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.DistributionRecipientDto;
import fr.shom.ping.model.dto.DistributionRecipientUpsertDto;
import fr.shom.ping.model.dto.WarningDistributionEvent;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.model.enums.DistributionEventType;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.properties.CartographyProperties;
import fr.shom.ping.properties.SubscriptionNotificationProperties;
import fr.shom.ping.repository.DistributionRecipientRepository;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.service.SmtpEmailService.EmailAttachment;
import fr.shom.ping.service.WarningDistributionHydratorService.DistributionSnapshot;
import fr.shom.ping.service.email.PisacEmailTemplate;
import fr.shom.ping.utils.PdfCartographyFrameResolver;
import fr.shom.ping.utils.PdfCartographyFrameResolver.PdfBandFrame;
import fr.shom.ping.utils.SerieS124Eligibility;
import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// PISAC (spec-009 §7.1): suite unitaria de elegibilidad S-124, boletin PDF en ingles, plantilla SOLAS EN y despacho post-commit
@ExtendWith(MockitoExtension.class)
class WarningDistributionAndPdfTest {

    private static final GeometryFactory WGS84_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    @Mock
    private DistributionRecipientRepository recipientRepository;

    @Mock
    private SerieRepository serieRepository;

    @Mock
    private PingApiTranslationsRegistry translationsRegistry;

    @Mock
    private CartographyService cartographyService;

    @Mock
    private WarningDistributionHydratorService hydratorService;

    @Mock
    private S124ExchangeSetLocator s124ExchangeSetLocator;

    private Serie s124CoastalSerie;
    private Serie noticeToMarinersSerie;

    @BeforeEach
    void setUp() {
        MaritimeService s124Producer = MaritimeService.builder()
            .id(UUID.randomUUID())
            .name("SHOMAR Venezuela")
            .s124DataProducer(true)
            .ihoProducerCode("VE00")
            .maritimeNoticeProducer(true)
            .build();

        s124CoastalSerie = Serie.builder()
            .id(UUID.randomUUID())
            .name("SHOMAR - AN")
            .internationalName("SHOMAR - NW")
            .s124Identifier("SHOMAR_NW")
            .type(SerieType.COASTAL_NAVIGATIONAL_WARNING)
            .maritimeService(s124Producer)
            .mandatoryLanguages(Set.of("es", "en"))
            .build();

        noticeToMarinersSerie = Serie.builder()
            .id(UUID.randomUUID())
            .name("AVISOS A LOS NAVEGANTES VE")
            .internationalName("NOTICES TO MARINERS VE")
            .type(SerieType.LOCAL_NOTICE_TO_MARINER)
            .maritimeService(s124Producer)
            .mandatoryLanguages(Set.of("es", "en"))
            .build();

        lenient().when(translationsRegistry.getWarningHazardTypeGeneralByEnumNameAndLang(
            WarningHazardTypeGeneral.AIDS_TO_NAVIGATION.name(), "en"))
            .thenReturn("Aids to Navigation");
        lenient().when(translationsRegistry.getWarningHazardTypeDetailsByEnumNameAndLang(
            WarningHazardTypeDetails.LIGHT_UNLIT.name(), "en"))
            .thenReturn("Light unlit");
    }

    @Test
    void liquibaseMigrationFileUsesLfAndIsRegisteredAtEndOfMasterChangelog() throws IOException {
        Path migrationPath = Path.of("src/main/resources/db/schemes/db.schemes-shomar-distribution-recipients.xml");
        Path masterSchemesPath = Path.of("src/main/resources/db/schemes/db.schemes.xml");

        assertThat(migrationPath).exists();
        assertThat(masterSchemesPath).exists();

        byte[] migrationBytes = Files.readAllBytes(migrationPath);
        for (byte b : migrationBytes) {
            assertThat(b).as("db.schemes-shomar-distribution-recipients.xml must use strict LF without CR").isNotEqualTo((byte) '\r');
        }

        String migrationXml = new String(migrationBytes, StandardCharsets.UTF_8);
        assertThat(migrationXml)
            .contains("DB.Schemes.SHOMAR.Distribution.Recipients")
            .contains("tableName=\"distribution_recipient\"")
            .contains("tableName=\"distribution_recipient_serie\"")
            .contains("onDelete=\"CASCADE\"");

        String masterXml = Files.readString(masterSchemesPath, StandardCharsets.UTF_8);
        assertThat(masterXml).contains("db/schemes/db.schemes-shomar-distribution-recipients.xml");
    }

    @Test
    void serieS124EligibilityAndRecipientAdminValidationEnforceBusinessRules() {
        // 1) Elegibilidad canonica S-124 en ingles
        assertThat(SerieS124Eligibility.isEnglishS124Capable(s124CoastalSerie)).isTrue();
        assertThat(SerieS124Eligibility.isEnglishS124Capable(noticeToMarinersSerie)).isFalse();

        Serie spanishOnlySerie = Serie.builder()
            .id(UUID.randomUUID())
            .name("ADVERTENCIA LOCAL SOLO ES")
            .type(SerieType.LOCAL_NAVIGATIONAL_WARNING)
            .maritimeService(s124CoastalSerie.getMaritimeService())
            .mandatoryLanguages(Set.of("es"))
            .build();
        assertThat(SerieS124Eligibility.isEnglishS124Capable(spanishOnlySerie)).isFalse();

        // 2) Validaciones de DistributionRecipientAdminService
        DistributionRecipientAdminService adminService =
            new DistributionRecipientAdminService(recipientRepository, serieRepository);

        // Rechazo de S124 puro cuando solo se seleccionan series no elegibles (Escenario B)
        when(recipientRepository.existsByEmailIgnoreCase("coord@example.org")).thenReturn(false);
        when(serieRepository.findAllById(Set.of(noticeToMarinersSerie.getId())))
            .thenReturn(List.of(noticeToMarinersSerie));

        DistributionRecipientUpsertDto s124OnPdfOnly = DistributionRecipientUpsertDto.builder()
            .name("Coordinator")
            .email("  COORD@EXAMPLE.ORG ")
            .deliveryFormat(DistributionDeliveryFormat.S124)
            .active(true)
            .serieIds(Set.of(noticeToMarinersSerie.getId()))
            .build();

        assertThatThrownBy(() -> adminService.create(s124OnPdfOnly, "admin@shn.gob.ve"))
            .isInstanceOf(BadRequestException.class)
            .hasMessage(DistributionRecipientAdminService.CODE_S124_UNSUPPORTED_SERIES);

        // Aceptacion de BOTH sobre mezcla de series S-124 + Solo-PDF y normalizacion de correo
        Set<UUID> mixedIds = Set.of(s124CoastalSerie.getId(), noticeToMarinersSerie.getId());
        when(serieRepository.findAllById(mixedIds)).thenReturn(List.of(s124CoastalSerie, noticeToMarinersSerie));
        when(recipientRepository.save(any(DistributionRecipient.class))).thenAnswer(inv -> inv.getArgument(0));

        DistributionRecipientUpsertDto validBoth = DistributionRecipientUpsertDto.builder()
            .name("  NAVAREA   IV  Coordinator ")
            .email("  NavArea4@NGA.MIL  ")
            .deliveryFormat(DistributionDeliveryFormat.BOTH)
            .active(true)
            .serieIds(mixedIds)
            .build();

        DistributionRecipientDto created = adminService.create(validBoth, "admin@shn.gob.ve");
        assertThat(created.name()).isEqualTo("NAVAREA IV Coordinator");
        assertThat(created.email()).isEqualTo("navarea4@nga.mil");
        assertThat(created.deliveryFormat()).isEqualTo(DistributionDeliveryFormat.BOTH);
        assertThat(created.series()).hasSize(2);

        // Rechazo 409 Conflict ante correo duplicado case-insensitive
        when(recipientRepository.existsByEmailIgnoreCase("navarea4@nga.mil")).thenReturn(true);
        assertThatThrownBy(() -> adminService.create(validBoth, "admin@shn.gob.ve"))
            .isInstanceOf(DuplicateDistributionRecipientException.class);

        // Rechazo de caracteres de control CRLF en correo/nombre (anti header-injection)
        DistributionRecipientUpsertDto crlfEmail = DistributionRecipientUpsertDto.builder()
            .name("Header Injection")
            .email("bad@example.org\r\nBcc:victim@example.org")
            .deliveryFormat(DistributionDeliveryFormat.PDF)
            .serieIds(Set.of(s124CoastalSerie.getId()))
            .build();
        assertThatThrownBy(() -> adminService.create(crlfEmail, "admin@shn.gob.ve"))
            .isInstanceOf(BadRequestException.class)
            .hasMessage(DistributionRecipientAdminService.CODE_INVALID_EMAIL);
    }

    @Test
    void englishPdfServiceGeneratesPublishedAndCancelledBulletinsInEnglishWithLogoQrAndCoordinates() throws IOException {
        SubscriptionNotificationProperties subProps = new SubscriptionNotificationProperties();
        subProps.setEmailFrontLinkRoot("https://pisac.shn.gob.ve");
        subProps.setEmailAccessWarningLink("/avurnav-notice/");

        CartographyProperties cartoProps = new CartographyProperties();
        WarningEnglishPdfService pdfService = new WarningEnglishPdfService(
            translationsRegistry,
            subProps,
            cartoProps,
            cartographyService
        );
        // Deshabilita llamada HTTP WMS en test unitario para ejercitar el renderizado esquematico resiliente offline
        pdfService.setWmsFetchEnabled(false);

        Warning publishedWarning = buildSampleEnglishWarning(WarningStatus.PUBLISHED);
        byte[] publishedPdf = pdfService.generateEnglishBulletinPdf(publishedWarning, false);

        assertThat(publishedPdf).hasSizeGreaterThan(4096);
        assertThat(new String(publishedPdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(pdfService.buildAttachmentFilename(publishedWarning, false)).isEqualTo("SHOMAR_NW_12_26.pdf");

        String publishedText = extractAllPdfText(publishedPdf);
        assertThat(publishedText)
            .contains("PISAC - Aquatic Safety Information Platform (SHOMAR Venezuela)")
            .contains("Warning - Notice Detail : SHOMAR - NW 12/26")
            .contains("State : In force")
            .contains("Aids to Navigation")
            .contains("Light unlit")
            .contains("10-36.50N 066-56.25W")
            .contains("Breakwater main light unlit at La Guaira port entrance.")
            .doesNotContain("en vigor")
            .doesNotContain("Advertencia - Detalle");

        // Boletin de cancelacion (D-2)
        Warning cancelledWarning = buildSampleEnglishWarning(WarningStatus.CANCELLED);
        cancelledWarning.setCancellationDate(Instant.parse("2026-12-21T22:30:00Z"));
        byte[] cancelledPdf = pdfService.generateEnglishBulletinPdf(cancelledWarning, true);

        assertThat(cancelledPdf).hasSizeGreaterThan(4096);
        assertThat(pdfService.buildAttachmentFilename(cancelledWarning, true))
            .isEqualTo("SHOMAR_NW_12_26_CANCELLED.pdf");

        String cancelledText = extractAllPdfText(cancelledPdf);
        assertThat(cancelledText)
            .contains("Warning - Notice Detail (CANCELLED) : SHOMAR - NW 12/26")
            .contains("STATUS: CANCELLED")
            .contains("no longer in force")
            .contains("State : Cancelled");
    }

    @Test
    void pisacEmailTemplateAndSmtpMultiAttachmentSupportEnglishSolasFooterAndResilience4jRetry() throws Exception {
        PisacEmailTemplate emailTemplate = new PisacEmailTemplate();
        String safeBody = emailTemplate.sanitizeContent("<p>Dear <strong>Coordinator</strong>, attached bulletin.</p>");

        // 1) Plantilla en ingles (D-1): <html lang="en">, logo cid:pisac-logo, encabezado PISAC y pie legal SOLAS en ingles
        String htmlEn = emailTemplate.renderHtml(
            "[PISAC - SHOMAR Venezuela] Published: SHOMAR - NW 12/26",
            safeBody,
            true,
            Locale.ENGLISH
        );
        String textEn = emailTemplate.renderText(
            "[PISAC - SHOMAR Venezuela] Published: SHOMAR - NW 12/26",
            safeBody,
            Locale.ENGLISH
        );

        assertThat(htmlEn)
            .contains("<html lang=\"en\">")
            .contains("cid:pisac-logo")
            .contains("PISAC")
            .contains("Plataforma de Informaci&oacute;n de Seguridad Acu&aacute;tica")
            .contains("SOLAS Convention")
            .contains("Bolivarian Republic of Venezuela")
            .doesNotContain("La plataforma PISAC est&aacute; implementada");

        assertThat(textEn)
            .contains("SOLAS Convention")
            .contains("unmonitored mailbox");

        // 2) Plantilla por defecto conserva espanol intacto
        String htmlEs = emailTemplate.renderHtml("Notificación PISAC", safeBody, true);
        assertThat(htmlEs).contains("<html lang=\"es\">").contains("Convenio SOLAS");

        // 3) SmtpEmailService.sendEmailWithAttachments con 2 adjuntos y reintento Resilience4j ante fallo transitorio
        SmtpEmailService smtpService = new SmtpEmailService(emailTemplate);
        ReflectionTestUtils.setField(smtpService, "smtpFrom", "shn_pisac@shn.gob.ve");
        ReflectionTestUtils.setField(smtpService, "smtpFromDisplayName", "PISAC - SHOMAR Venezuela");
        smtpService.setRetryInitialIntervalMs(5L);

        AtomicInteger sendAttempts = new AtomicInteger(0);
        List<MimeMessage> deliveredMessages = new ArrayList<>();

        JavaMailSenderImpl fakeSender = new JavaMailSenderImpl() {
            @Override
            public void send(MimeMessage mimeMessage) {
                int attempt = sendAttempts.incrementAndGet();
                if (attempt == 1) {
                    throw new MailSendException("Temporary SMTP error", new MessagingException("421 Try again"));
                }
                deliveredMessages.add(mimeMessage);
            }
        };
        smtpService.setMailSenderFactory(() -> fakeSender);

        EmailToSend emailToSend = EmailToSend.builder()
            .recipients("navarea4@nga.mil")
            .subject("[PISAC - SHOMAR Venezuela] Published: SHOMAR - NW 12/26")
            .body("<p>English distribution body.</p>")
            .build();

        List<EmailAttachment> attachments = List.of(
            new EmailAttachment(
                "SHOMAR_-_NW_12_26.pdf",
                new ByteArrayResource("%PDF-1.7 sample".getBytes(StandardCharsets.UTF_8)),
                WarningDistributionService.PDF_MIME
            ),
            new EmailAttachment(
                "124VE00NW260012E.ZIP",
                new ByteArrayResource("PK\003\004samplezip".getBytes(StandardCharsets.UTF_8)),
                WarningDistributionService.ZIP_MIME
            )
        );

        boolean delivered = smtpService.sendEmailWithAttachments(emailToSend, attachments, Locale.ENGLISH);
        assertThat(delivered).isTrue();
        assertThat(sendAttempts.get()).isEqualTo(2);
        assertThat(deliveredMessages).hasSize(1);

        MimeMessage msg = deliveredMessages.get(0);
        msg.saveChanges();
        assertThat(msg.getAllRecipients()).hasSize(1);
        assertThat(msg.getAllRecipients()[0].toString()).isEqualTo("navarea4@nga.mil");
        assertThat(msg.getHeader("Auto-Submitted")).containsExactly("auto-generated");

        List<String> attachedNames = collectAttachmentFilenames(msg);
        assertThat(attachedNames).contains("SHOMAR_-_NW_12_26.pdf", "124VE00NW260012E.ZIP");
    }

    @Test
    void distributionServiceDispatchesPublishedAndCancelledAttachmentsPerFormatAndIsolatesFailures(
        @TempDir Path tempDir
    ) throws Exception {
        WarningEnglishPdfService englishPdfService = mock(WarningEnglishPdfService.class);
        SmtpEmailService smtpEmailService = mock(SmtpEmailService.class);

        WarningDistributionService distributionService = new WarningDistributionService(
            Runnable::run,
            hydratorService,
            englishPdfService,
            s124ExchangeSetLocator,
            smtpEmailService
        );

        Path englishZip = tempDir.resolve("124VE00NW260012E.ZIP");
        Files.writeString(englishZip, "PK-FAKE-ENGLISH-EXCHANGE-SET", StandardCharsets.UTF_8);

        DistributionRecipient pdfRecipient = buildRecipient("Authority PDF", "pdf@example.org", DistributionDeliveryFormat.PDF);
        DistributionRecipient s124Recipient = buildRecipient("Authority S124", "s124@example.org", DistributionDeliveryFormat.S124);
        DistributionRecipient bothRecipient = buildRecipient("Authority BOTH", "both@example.org", DistributionDeliveryFormat.BOTH);

        // --- CASO A: PUBLISHED sobre serie S-124 elegible ---
        Warning publishedS124 = buildSampleEnglishWarning(WarningStatus.PUBLISHED);
        when(hydratorService.loadSnapshot(publishedS124.getId()))
            .thenReturn(Optional.of(new DistributionSnapshot(
                publishedS124,
                List.of(pdfRecipient, s124Recipient, bothRecipient)
            )));
        when(s124ExchangeSetLocator.getDownloadZip(publishedS124)).thenReturn(englishZip);
        when(englishPdfService.generateEnglishBulletinPdf(publishedS124, false))
            .thenReturn("%PDF-PUBLISHED".getBytes(StandardCharsets.UTF_8));
        when(englishPdfService.buildAttachmentFilename(publishedS124, false)).thenReturn("SHOMAR_-_NW_12_26.pdf");
        when(englishPdfService.buildWarningPortalUrl(publishedS124))
            .thenReturn("https://pisac.shn.gob.ve/avurnav-notice/" + publishedS124.getId());
        when(smtpEmailService.sendEmailWithAttachments(any(), any(), eq(Locale.ENGLISH))).thenReturn(true);

        distributionService.onWarningDistributionEvent(
            new WarningDistributionEvent(publishedS124.getId(), DistributionEventType.PUBLISHED, Instant.now())
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailAttachment>> attachmentsCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<EmailToSend> emailCaptor = ArgumentCaptor.forClass(EmailToSend.class);
        verify(smtpEmailService, times(3)).sendEmailWithAttachments(
            emailCaptor.capture(),
            attachmentsCaptor.capture(),
            eq(Locale.ENGLISH)
        );

        List<EmailToSend> sentEmailsA = emailCaptor.getAllValues();
        List<List<EmailAttachment>> sentAttachmentsA = attachmentsCaptor.getAllValues();

        assertThat(sentEmailsA.get(0).getRecipients()).isEqualTo("pdf@example.org");
        assertThat(sentEmailsA.get(0).getSubject()).isEqualTo("[PISAC - SHOMAR Venezuela] Published: SHOMAR - NW 12/26");
        assertThat(sentAttachmentsA.get(0)).extracting(EmailAttachment::filename).containsExactly("SHOMAR_-_NW_12_26.pdf");

        assertThat(sentEmailsA.get(1).getRecipients()).isEqualTo("s124@example.org");
        assertThat(sentAttachmentsA.get(1)).extracting(EmailAttachment::filename).containsExactly("124VE00NW260012E.ZIP");

        assertThat(sentEmailsA.get(2).getRecipients()).isEqualTo("both@example.org");
        assertThat(sentAttachmentsA.get(2)).extracting(EmailAttachment::filename)
            .containsExactly("SHOMAR_-_NW_12_26.pdf", "124VE00NW260012E.ZIP");

        // --- CASO B: CANCELLED (D-2) -> TODOS reciben *_CANCELLED.pdf y CERO .ZIP ---
        org.mockito.Mockito.clearInvocations(smtpEmailService, s124ExchangeSetLocator);
        Warning cancelledS124 = buildSampleEnglishWarning(WarningStatus.CANCELLED);
        cancelledS124.setCancellationDate(Instant.parse("2026-12-21T23:00:00Z"));
        when(hydratorService.loadSnapshot(cancelledS124.getId()))
            .thenReturn(Optional.of(new DistributionSnapshot(
                cancelledS124,
                List.of(pdfRecipient, s124Recipient, bothRecipient)
            )));
        when(englishPdfService.generateEnglishBulletinPdf(cancelledS124, true))
            .thenReturn("%PDF-CANCELLED".getBytes(StandardCharsets.UTF_8));
        when(englishPdfService.buildAttachmentFilename(cancelledS124, true))
            .thenReturn("SHOMAR_-_NW_12_26_CANCELLED.pdf");
        when(englishPdfService.buildWarningPortalUrl(cancelledS124))
            .thenReturn("https://pisac.shn.gob.ve/avurnav-notice/" + cancelledS124.getId());
        when(smtpEmailService.sendEmailWithAttachments(any(), any(), eq(Locale.ENGLISH))).thenReturn(true);

        distributionService.processDistributionNow(
            new WarningDistributionEvent(cancelledS124.getId(), DistributionEventType.CANCELLED, Instant.now())
        );

        verify(s124ExchangeSetLocator, never()).getDownloadZip(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailAttachment>> cancelAttCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<EmailToSend> cancelEmailCaptor = ArgumentCaptor.forClass(EmailToSend.class);
        verify(smtpEmailService, times(3)).sendEmailWithAttachments(
            cancelEmailCaptor.capture(),
            cancelAttCaptor.capture(),
            eq(Locale.ENGLISH)
        );

        for (EmailToSend cancelMail : cancelEmailCaptor.getAllValues()) {
            assertThat(cancelMail.getSubject()).isEqualTo("[PISAC - SHOMAR Venezuela] CANCELLED: SHOMAR - NW 12/26");
            assertThat(cancelMail.getBody()).contains("officially <strong>CANCELLED</strong>");
        }
        for (List<EmailAttachment> cancelAtts : cancelAttCaptor.getAllValues()) {
            assertThat(cancelAtts).extracting(EmailAttachment::filename)
                .containsExactly("SHOMAR_-_NW_12_26_CANCELLED.pdf");
        }

        // --- CASO C: Escenario B (Aviso a los Navegantes no S-124) + aislamiento de fallo SMTP por destinatario ---
        org.mockito.Mockito.clearInvocations(smtpEmailService, s124ExchangeSetLocator);
        Warning publishedNotice = buildSampleEnglishWarning(WarningStatus.PUBLISHED);
        publishedNotice.setSerie(noticeToMarinersSerie);
        publishedNotice.setNameOfSeries(noticeToMarinersSerie.getName());

        when(hydratorService.loadSnapshot(publishedNotice.getId()))
            .thenReturn(Optional.of(new DistributionSnapshot(
                publishedNotice,
                List.of(pdfRecipient, s124Recipient, bothRecipient)
            )));
        when(englishPdfService.generateEnglishBulletinPdf(publishedNotice, false))
            .thenReturn("%PDF-NOTICE".getBytes(StandardCharsets.UTF_8));
        when(englishPdfService.buildAttachmentFilename(publishedNotice, false))
            .thenReturn("NOTICES_TO_MARINERS_VE_12_26.pdf");
        when(englishPdfService.buildWarningPortalUrl(publishedNotice))
            .thenReturn("https://pisac.shn.gob.ve/avurnav-notice/" + publishedNotice.getId());

        // Simula excepcion en el primer destinatario (pdfRecipient) y exito en el siguiente (bothRecipient)
        when(smtpEmailService.sendEmailWithAttachments(any(), any(), eq(Locale.ENGLISH)))
            .thenThrow(new RuntimeException("Simulated SMTP failure for pdf@example.org"))
            .thenReturn(true);

        distributionService.processDistributionNow(
            new WarningDistributionEvent(publishedNotice.getId(), DistributionEventType.PUBLISHED, Instant.now())
        );

        // s124Recipient (S124 puro) se omite sin adjuntar ZIP invalido; pdfRecipient falla aislado y bothRecipient recibe su PDF
        verify(s124ExchangeSetLocator, never()).getDownloadZip(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailAttachment>> noticeAttCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<EmailToSend> noticeEmailCaptor = ArgumentCaptor.forClass(EmailToSend.class);
        verify(smtpEmailService, times(2)).sendEmailWithAttachments(
            noticeEmailCaptor.capture(),
            noticeAttCaptor.capture(),
            eq(Locale.ENGLISH)
        );
        assertThat(noticeEmailCaptor.getAllValues()).extracting(EmailToSend::getRecipients)
            .containsExactly("pdf@example.org", "both@example.org");
        assertThat(noticeAttCaptor.getAllValues().get(1)).extracting(EmailAttachment::filename)
            .containsExactly("NOTICES_TO_MARINERS_VE_12_26.pdf");

        // --- CASO D (M-2): fallo al generar PDF no bloquea el envio de 124VE00*E.ZIP a destinatarios S124 / BOTH ---
        org.mockito.Mockito.clearInvocations(smtpEmailService, s124ExchangeSetLocator, englishPdfService);
        Warning publishedPdfFail = buildSampleEnglishWarning(WarningStatus.PUBLISHED);
        when(hydratorService.loadSnapshot(publishedPdfFail.getId()))
            .thenReturn(Optional.of(new DistributionSnapshot(
                publishedPdfFail,
                List.of(pdfRecipient, s124Recipient, bothRecipient)
            )));
        when(s124ExchangeSetLocator.getDownloadZip(publishedPdfFail)).thenReturn(englishZip);
        when(englishPdfService.generateEnglishBulletinPdf(publishedPdfFail, false))
            .thenThrow(new InternalError("Simulated missing fontconfig in headless container"));
        when(englishPdfService.buildWarningPortalUrl(publishedPdfFail))
            .thenReturn("https://pisac.shn.gob.ve/avurnav-notice/" + publishedPdfFail.getId());
        when(smtpEmailService.sendEmailWithAttachments(any(), any(), eq(Locale.ENGLISH))).thenReturn(true);

        distributionService.processDistributionNow(
            new WarningDistributionEvent(publishedPdfFail.getId(), DistributionEventType.PUBLISHED, Instant.now())
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailAttachment>> fallbackAttCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<EmailToSend> fallbackEmailCaptor = ArgumentCaptor.forClass(EmailToSend.class);
        verify(smtpEmailService, times(2)).sendEmailWithAttachments(
            fallbackEmailCaptor.capture(),
            fallbackAttCaptor.capture(),
            eq(Locale.ENGLISH)
        );
        assertThat(fallbackEmailCaptor.getAllValues()).extracting(EmailToSend::getRecipients)
            .containsExactly("s124@example.org", "both@example.org");
        assertThat(fallbackAttCaptor.getAllValues().get(0)).extracting(EmailAttachment::filename)
            .containsExactly("124VE00NW260012E.ZIP");
        assertThat(fallbackAttCaptor.getAllValues().get(1)).extracting(EmailAttachment::filename)
            .containsExactly("124VE00NW260012E.ZIP");
    }

    @Test
    void distributionMailDispatcherDoesNotSuppressSpringBootDefaultApplicationTaskExecutor() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
            .withUserConfiguration(SpringAsyncConfig.class, WarningDistributionAsyncConfig.class)
            .run(context -> {
                // 1) applicationTaskExecutor / taskExecutor sigue auto-configurado como unico Executor/TaskExecutor de @Async
                assertThat(context).hasBean("applicationTaskExecutor");
                assertThat(context).hasBean("taskExecutor");
                assertThat(context.getBeansOfType(Executor.class)).containsOnlyKeys("applicationTaskExecutor");
                assertThat(context.getBeansOfType(TaskExecutor.class)).containsOnlyKeys("applicationTaskExecutor");

                ThreadPoolTaskExecutor defaultAsyncExecutor =
                    context.getBean("applicationTaskExecutor", ThreadPoolTaskExecutor.class);
                assertThat(defaultAsyncExecutor.getThreadNamePrefix()).doesNotStartWith("pisac-dist-mail-");

                // 2) El despachador dedicado de correo corre en su propio pool aislado pisac-dist-mail-*
                DistributionMailDispatcher mailDispatcher = context.getBean(DistributionMailDispatcher.class);
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<String> threadNameRef = new AtomicReference<>();
                mailDispatcher.dispatch(() -> {
                    threadNameRef.set(Thread.currentThread().getName());
                    latch.countDown();
                });

                assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(threadNameRef.get()).startsWith("pisac-dist-mail-");
            });
    }

    @Test
    void englishPdfWmsGetMapIncludesMandatoryStylesParameterValidatesSchemeAndToleratesLinkageErrors() throws Exception {
        // 1) Verificacion unitaria directa de la URL WMS 1.1.1 (TRANSPARENT=true, STYLES=raster por banda y STYLES= vacio en grupo)
        URI base = URI.create("http://127.0.0.1:8082/geoserver/");
        double[] bbox = new double[]{-7455000.0, 1184000.0, -7448000.0, 1188500.0};

        URI bandUri = WarningEnglishPdfService.buildWmsGetMapUri(
            base, "pisac_shn", "pisac_shn:banda5", WarningEnglishPdfService.WMS_SINGLE_BAND_STYLE, bbox
        );
        assertThat(bandUri.toString())
            .startsWith("http://127.0.0.1:8082/geoserver/pisac_shn/wms?")
            .contains("SERVICE=WMS")
            .contains("VERSION=1.1.1")
            .contains("REQUEST=GetMap")
            .contains("TRANSPARENT=true")
            .doesNotContain("BGCOLOR=")
            .contains("LAYERS=pisac_shn%3Abanda5")
            .contains("&STYLES=raster&")
            .contains("SRS=EPSG%3A3857");

        URI groupUri = WarningEnglishPdfService.buildWmsGetMapUri(
            base, "pisac_shn", "pisac_shn:cartografia_ve_pdf", WarningEnglishPdfService.WMS_GROUP_DEFAULT_STYLE, bbox
        );
        assertThat(groupUri.toString())
            .contains("TRANSPARENT=true")
            .contains("LAYERS=pisac_shn%3Acartografia_ve_pdf")
            .contains("&STYLES=&");

        // 2) Validacion anti-SSRF de esquema y host
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("http://127.0.0.1:8082/geoserver"))).isTrue();
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("https://localhost:8082/geoserver"))).isTrue();
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("file://localhost/etc/passwd"))).isFalse();
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("ftp://127.0.0.1:21/geoserver"))).isFalse();
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("http://169.254.169.254/latest"))).isFalse();
        assertThat(WarningEnglishPdfService.isAllowedLocalGeoserverUri(URI.create("http://external.example.org/geoserver"))).isFalse();

        // 3) Prueba extremo a extremo contra servidor HTTP loopback:
        //    banda5 con margen transparente (> 3 % collar) -> desciende a banda4 recalculando bbox3857 a escala 1:55.000
        List<String> capturedRequests = new CopyOnWriteArrayList<>();
        byte[] collarMostlyEmptyPng = createCollarPng(64, 64, 0.45);
        byte[] fullyEmptyPng = createCollarPng(64, 64, 1.0);
        byte[] fullCoverageChartPng = createCollarPng(64, 64, 0.0);
        java.util.concurrent.atomic.AtomicBoolean returnFullyEmptyForBand5 =
            new java.util.concurrent.atomic.AtomicBoolean(false);

        HttpServer wmsStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        wmsStub.createContext("/geoserver/pisac_shn/wms", exchange -> {
            String rawQuery = exchange.getRequestURI().getRawQuery();
            capturedRequests.add(rawQuery);
            byte[] payload;
            if (rawQuery != null && (rawQuery.contains("banda4") || rawQuery.contains("cartografia_ve_pdf"))) {
                payload = fullCoverageChartPng;
            } else if (returnFullyEmptyForBand5.get()) {
                payload = fullyEmptyPng;
            } else {
                payload = collarMostlyEmptyPng;
            }
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        wmsStub.start();
        try {
            int port = wmsStub.getAddress().getPort();
            SubscriptionNotificationProperties subProps = new SubscriptionNotificationProperties();
            subProps.setEmailFrontLinkRoot("https://pisac.shn.gob.ve");
            subProps.setEmailAccessWarningLink("/avurnav-notice/");

            CartographyProperties cartoProps = new CartographyProperties();
            cartoProps.setGeoserverUrl("http://127.0.0.1:" + port + "/geoserver");
            cartoProps.setGeoserverWorkspace("pisac_shn");
            cartoProps.setGeoserverPdfLayerGroup("cartografia_ve_pdf");

            when(cartographyService.getBandExtents()).thenReturn(List.<Number[]>of(
                new Number[]{5, -67.5, 10.0, -66.0, 11.0},
                new Number[]{4, -68.0, 9.5, -65.5, 11.5}
            ));

            WarningEnglishPdfService pdfService = new WarningEnglishPdfService(
                translationsRegistry, subProps, cartoProps, cartographyService
            );
            byte[] pdfBytes = pdfService.generateEnglishBulletinPdf(buildSampleEnglishWarning(WarningStatus.PUBLISHED), false);
            assertThat(pdfBytes).hasSizeGreaterThan(4096);
            assertThat(capturedRequests).hasSize(2);
            assertThat(capturedRequests.get(0))
                .contains("LAYERS=pisac_shn%3Abanda5")
                .contains("STYLES=raster")
                .contains("TRANSPARENT=true");
            assertThat(capturedRequests.get(1))
                .contains("LAYERS=pisac_shn%3Abanda4")
                .contains("STYLES=raster")
                .contains("TRANSPARENT=true");
            // El BBOX recalculado para banda4 (1:55.000) es mayor que el de banda5 (1:18.000)
            assertThat(extractBboxWidthFromQuery(capturedRequests.get(1)))
                .isGreaterThan(extractBboxWidthFromQuery(capturedRequests.get(0)) * 2.5);

            // 4) Si la unica banda en indice viene 100 % vacia, cae al grupo cartografia_ve_pdf
            capturedRequests.clear();
            returnFullyEmptyForBand5.set(true);
            when(cartographyService.getBandExtents()).thenReturn(List.<Number[]>of(
                new Number[]{5, -67.5, 10.0, -66.0, 11.0}
            ));
            byte[] fallbackGroupPdf = pdfService.generateEnglishBulletinPdf(buildSampleEnglishWarning(WarningStatus.PUBLISHED), false);
            assertThat(fallbackGroupPdf).hasSizeGreaterThan(4096);
            assertThat(capturedRequests).hasSize(2);
            assertThat(capturedRequests.get(1))
                .contains("LAYERS=pisac_shn%3Acartografia_ve_pdf")
                .contains("STYLES=&");

            // 5) Resiliencia M-2 ante InternalError durante renderizado del recuadro cartografico
            when(cartographyService.getBandExtents()).thenThrow(new InternalError("Simulated headless fontconfig error"));
            byte[] resilientPdf = pdfService.generateEnglishBulletinPdf(buildSampleEnglishWarning(WarningStatus.PUBLISHED), false);
            assertThat(new String(resilientPdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        } finally {
            wmsStub.stop(0);
        }
    }

    @Test
    void pdfCartographyFrameResolverMatchesBandScalesClampsToChartEdgesAndMeasuresAlphaCollar() {
        double[] pt3857 = PdfCartographyFrameResolver.toMercator3857(-66.9375, 10.6083333);
        double[] pointExtent = new double[]{pt3857[0], pt3857[1], pt3857[0], pt3857[1]};

        List<Number[]> extents = List.of(
            new Number[]{6, -66.95, 10.59, -66.92, 10.63},
            new Number[]{3, -69.0, 9.5, -64.0, 12.5},
            new Number[]{2, -76.0, 5.8, -55.0, 20.7}
        );

        PdfBandFrame b6Frame = PdfCartographyFrameResolver.resolveSingleBandPdfFrame(pointExtent, 920, 600, 181, extents, 6);
        assertThat(b6Frame.band()).isEqualTo(6);
        double b6Width = b6Frame.bbox3857()[2] - b6Frame.bbox3857()[0];
        assertThat(b6Width).isBetween(600.0, 750.0);

        PdfBandFrame b3Frame = PdfCartographyFrameResolver.resolveSingleBandPdfFrame(pointExtent, 920, 600, 181, extents, 3);
        assertThat(b3Frame.band()).isEqualTo(3);
        double b3Width = b3Frame.bbox3857()[2] - b3Frame.bbox3857()[0];
        assertThat(b3Width).isBetween(22000.0, 26000.0);

        // Poligono costero extenso (~30 km) que excede la carta de banda 6 -> desciende automaticamente a banda 3
        double[] wideCoastalExtent = new double[]{
            pt3857[0] - 15000.0, pt3857[1] - 9000.0, pt3857[0] + 15000.0, pt3857[1] + 9000.0
        };
        PdfBandFrame autoSteppedFrame = PdfCartographyFrameResolver.resolveSingleBandPdfFrame(
            wideCoastalExtent, 920, 600, 181, extents, 6
        );
        assertThat(autoSteppedFrame.band()).isEqualTo(3);

        // Medicion de canal alfa en collar transparente
        BufferedImage cleanImg = createArgbCollarImage(200, 200, 0.02);
        BufferedImage collarImg = createArgbCollarImage(200, 200, 0.25);
        assertThat(PdfCartographyFrameResolver.measureEmptyRatio(cleanImg))
            .isLessThanOrEqualTo(PdfCartographyFrameResolver.PDF_MAX_EMPTY_RATIO);
        assertThat(PdfCartographyFrameResolver.measureEmptyRatio(collarImg))
            .isGreaterThan(PdfCartographyFrameResolver.PDF_MAX_EMPTY_RATIO);
    }

    private static double extractBboxWidthFromQuery(String rawQuery) {
        for (String param : rawQuery.split("&")) {
            if (param.startsWith("BBOX=")) {
                String decoded = java.net.URLDecoder.decode(param.substring(5), StandardCharsets.UTF_8);
                String[] parts = decoded.split(",");
                return Double.parseDouble(parts[2]) - Double.parseDouble(parts[0]);
            }
        }
        throw new IllegalArgumentException("BBOX missing in query: " + rawQuery);
    }

    private static BufferedImage createArgbCollarImage(int w, int h, double emptyFraction) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int opaqueStartX = (int) Math.round(w * emptyFraction);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(227, 244, 250, 255));
            g.fillRect(opaqueStartX, 0, Math.max(0, w - opaqueStartX), h);
            if (opaqueStartX < w) {
                g.setColor(new Color(180, 160, 110, 255));
                g.fillRect(Math.max(opaqueStartX, w / 2), h / 4, w / 4, h / 4);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private static byte[] createCollarPng(int w, int h, double emptyFraction) throws IOException {
        BufferedImage img = createArgbCollarImage(w, h, emptyFraction);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private Warning buildSampleEnglishWarning(WarningStatus status) {
        SubArea subArea = SubArea.builder()
            .id(UUID.randomUUID())
            .name("Costa Central")
            .internationalName("Central Coast")
            .build();
        GeneralArea generalArea = GeneralArea.builder()
            .id(subArea.getId())
            .name("Costa Central")
            .position(1)
            .subArea(subArea)
            .build();

        // Coordenada real costa venezolana (La Guaira): lon -66.9375, lat 10.6083333 -> 10-36.50N 066-56.25W
        Point point = WGS84_FACTORY.createPoint(new Coordinate(-66.9375, 10.6083333333));
        point.setSRID(4326);
        Feature feature = Feature.builder().geometry(point).build();

        FeaturePart part = FeaturePart.builder()
            .position(1)
            .geometries(Set.of(feature))
            .warningHazardTypeDetails(Set.of(WarningHazardTypeDetails.LIGHT_UNLIT))
            .fixedDateRanges(new TreeSet<>(Set.of(FixedDateRange.builder()
                .dateStart(LocalDate.of(2026, 12, 21))
                .dateEnd(LocalDate.of(2027, 1, 15))
                .build())))
            .information(Set.of(
                LocalizedText.builder().language("es").text("Luz principal apagada en rompeolas de La Guaira.").build(),
                LocalizedText.builder().language("en").text("Breakwater main light unlit at La Guaira port entrance.").build()
            ))
            .build();

        return Warning.builder()
            .id(UUID.randomUUID())
            .serie(s124CoastalSerie)
            .nameOfSeries(s124CoastalSerie.getName())
            .serieS124Identifier("SHOMAR_NW")
            .maritimeServiceihoProducerCode("VE00")
            .warningNumber(12)
            .year(2026)
            .productionAgency("SHOMAR Venezuela")
            .status(status)
            .publicationTime(Instant.parse("2026-12-21T18:00:00Z"))
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .generalAreas(new TreeSet<>(Set.of(generalArea)))
            .featureParts(new TreeSet<>(Set.of(part)))
            .build();
    }

    private DistributionRecipient buildRecipient(String name, String email, DistributionDeliveryFormat format) {
        return DistributionRecipient.builder()
            .id(UUID.randomUUID())
            .name(name)
            .email(email)
            .deliveryFormat(format)
            .active(true)
            .series(Set.of(s124CoastalSerie))
            .createdAtUtc(Instant.now())
            .updatedAtUtc(Instant.now())
            .build();
    }

    private static String extractAllPdfText(byte[] pdfBytes) throws IOException {
        StringBuilder allText = new StringBuilder();
        try (PdfDocument pdfDoc = new PdfDocument(new PdfReader(new ByteArrayInputStream(pdfBytes)))) {
            for (int page = 1; page <= pdfDoc.getNumberOfPages(); page++) {
                allText.append(PdfTextExtractor.getTextFromPage(pdfDoc.getPage(page))).append(' ');
            }
        }
        return allText.toString().replaceAll("\\s+", " ").trim();
    }

    private static List<String> collectAttachmentFilenames(Part part) throws Exception {
        List<String> filenames = new ArrayList<>();
        if (part.getFileName() != null && Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
            filenames.add(part.getFileName());
        }
        Object content = part.getContent();
        if (content instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bodyPart = multipart.getBodyPart(i);
                filenames.addAll(collectAttachmentFilenames(bodyPart));
            }
        }
        return filenames;
    }
}
