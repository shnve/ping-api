package fr.shom.ping.service;

import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.properties.UserManualProperties;
import fr.shom.ping.repository.ServiceUserRepository;
import java.net.MalformedURLException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.FileUrlResource;
import org.springframework.core.io.Resource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * PISAC (v1.0.5): servicio programado que verifica en el realm {@code ping-pro} de Keycloak cuándo los usuarios
 * institucionales recién creados (OCHINA, Guardacostas o INEA) completan la validación de su correo y definición de
 * contraseña, enviándoles una única vez el Manual de Usuario Institucional en PDF junto con las instrucciones para
 * configurar alertas por correo.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserManualOnboardingService {

    public static final String EMAIL_SUBJECT = "PISAC - SHOMAR: Manual de Usuario Institucional y configuración de alertas";
    public static final String PDF_CONTENT_TYPE = "application/pdf";

    private static final String DEFAULT_CLASSPATH_PDF = "manual/manual-usuario-institucional-pisac.pdf";
    private static final String DEFAULT_ATTACHMENT_FILENAME = "Manual_Usuario_Institucional_PISAC_SHOMAR.pdf";
    private static final String SUPPORT_EMAIL = "shnayunav@shn.gob.ve";

    private final UserManualProperties userManualProperties;
    private final ServiceUserRepository serviceUserRepository;

    @Qualifier("proRealmResource")
    private final RealmResource proRealmResource;

    private final SmtpEmailService smtpEmailService;

    @Scheduled(fixedDelayString = "${ping.user-manual.poll-delay-ms:60000}")
    @SchedulerLock(
        name = "ping-scheduler_userManual_processPendingDeliveries",
        lockAtLeastFor = "PT5S",
        lockAtMostFor = "PT5M"
    )
    public void processPendingDeliveries() {
        if (!userManualProperties.isEnabled()) {
            return;
        }

        final List<ServiceUser> pendingUsers = serviceUserRepository.findAllPendingManualDelivery();
        if (pendingUsers == null || pendingUsers.isEmpty()) {
            return;
        }

        final Resource manualResource = resolveManualResource(userManualProperties.getPdfPath());
        final String attachmentFilename = StringUtils.defaultIfBlank(
            StringUtils.trimToNull(userManualProperties.getAttachmentFilename()), DEFAULT_ATTACHMENT_FILENAME);

        for (ServiceUser user : pendingUsers) {
            processSingleUser(user, manualResource, attachmentFilename);
        }
    }

    private void processSingleUser(ServiceUser user, Resource manualResource, String attachmentFilename) {
        if (user == null || user.getKeycloakId() == null) {
            log.warn("Usuario institucional omitido para envío de manual por carecer de keycloakId (id={})",
                user != null ? user.getId() : null);
            return;
        }

        try {
            final UserRepresentation rep = proRealmResource.users()
                .get(user.getKeycloakId().toString())
                .toRepresentation();

            if (!isEmailVerifiedAndActivated(rep)) {
                return;
            }

            final EmailToSend emailToSend = EmailToSend.builder()
                .recipients(user.getEmail())
                .subject(EMAIL_SUBJECT)
                .body(buildOnboardingEmailBody(user))
                .build();

            final boolean sent = smtpEmailService.sendEmailWithAttachment(
                emailToSend,
                attachmentFilename,
                manualResource,
                PDF_CONTENT_TYPE
            );

            if (sent) {
                user.setManualSentAt(Instant.now());
                user.setManualDeliveryPending(false);
                serviceUserRepository.save(user);
                log.info("Manual de usuario institucional enviado exitosamente a '{}' (userId={})",
                    user.getEmail(), user.getId());
            } else {
                log.warn("Envío SMTP del manual institucional no completado para '{}' (userId={}); se reintentará en el próximo ciclo",
                    user.getEmail(), user.getId());
            }
        } catch (jakarta.ws.rs.NotFoundException | NotFoundException ex) {
            log.warn("Cuenta Keycloak no encontrada en ping-pro para usuario institucional '{}' (keycloakId={}); se continúa con el lote",
                user.getEmail(), user.getKeycloakId());
        } catch (Exception ex) {
            log.error("Error procesando envío de manual institucional para usuario '{}' (userId={}): {}",
                user.getEmail(), user.getId(), ex.getMessage(), ex);
        }
    }

    static boolean isEmailVerifiedAndActivated(UserRepresentation rep) {
        if (rep == null || !Boolean.TRUE.equals(rep.isEmailVerified())) {
            return false;
        }
        final List<String> requiredActions = rep.getRequiredActions();
        if (requiredActions == null || requiredActions.isEmpty()) {
            return true;
        }
        return !requiredActions.contains(KeycloakService.ACTION_VERIFY_EMAIL)
            && !requiredActions.contains(KeycloakService.ACTION_UPDATE_PASSWORD);
    }

    static Resource resolveManualResource(String configuredPath) {
        final String path = StringUtils.trimToEmpty(configuredPath);
        if (path.isEmpty()) {
            return new ClassPathResource(DEFAULT_CLASSPATH_PDF);
        }
        if (StringUtils.startsWithIgnoreCase(path, "classpath:")) {
            final String cp = StringUtils.removeStartIgnoreCase(path, "classpath:").replaceFirst("^/+", "");
            return new ClassPathResource(cp);
        }
        if (StringUtils.startsWithIgnoreCase(path, "file:")) {
            try {
                return new FileUrlResource(path);
            } catch (MalformedURLException ex) {
                return new FileSystemResource(StringUtils.removeStartIgnoreCase(path, "file:"));
            }
        }
        return new FileSystemResource(Path.of(path).normalize());
    }

    static String buildOnboardingEmailBody(ServiceUser user) {
        final String fullName = buildFullName(user);
        final String greeting = StringUtils.isNotBlank(fullName)
            ? "Estimado(a) <strong>" + StringEscapeUtils.escapeHtml4(fullName) + "</strong>:"
            : "Estimado(a) usuario(a):";

        return "<p>" + greeting + "</p>"
            + "<p>Le confirmamos que su cuenta institucional en la <strong>Plataforma de Informaci&oacute;n de Seguridad Acu&aacute;tica (PISAC)</strong> "
            + "ya se encuentra activa. Adjunto a este mensaje encontrar&aacute; el <strong>Manual de Usuario para Organismos Asociados</strong> "
            + "en formato PDF con la gu&iacute;a operativa paso a paso de la plataforma.</p>"
            + "<blockquote>"
            + "<p><strong>Importante &mdash; Configuraci&oacute;n de alertas por correo electr&oacute;nico:</strong></p>"
            + "<p>Para recibir de forma autom&aacute;tica en su correo electr&oacute;nico las notificaciones de nuevas "
            + "<strong>advertencias n&aacute;uticas y avisos a los navegantes</strong> en vigencia, debe crear sus suscripciones ingresando en el portal a "
            + "<strong>Mis suscripciones &rarr; Advertencias y avisos &rarr; Crear nueva suscripci&oacute;n</strong> y seleccionar "
            + "<strong>S&iacute;</strong> en <strong>&iquest;Activar notificaciones por correo?</strong> "
            + "(consulte la <strong>Secci&oacute;n 6</strong> del manual adjunto para el paso a paso detallado).</p>"
            + "</blockquote>"
            + "<p>Para cualquier consulta o soporte t&eacute;cnico, comun&iacute;quese a trav&eacute;s del correo "
            + "<a href=\"mailto:" + SUPPORT_EMAIL + "\">" + SUPPORT_EMAIL + "</a>.</p>";
    }

    private static String buildFullName(ServiceUser user) {
        if (user == null) {
            return "";
        }
        final String first = StringUtils.trimToEmpty(user.getFirstname());
        final String last = StringUtils.trimToEmpty(user.getLastname());
        return StringUtils.normalizeSpace((first + " " + last).trim());
    }
}
