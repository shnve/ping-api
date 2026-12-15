package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.KeycloakUserCreationException;
import fr.shom.ping.model.KeycloakError;
import fr.shom.ping.model.PublicUser;
import fr.shom.ping.model.dto.CreateProUserDto;
import fr.shom.ping.model.dto.CreatePublicUserDto;
import fr.shom.ping.model.enums.ProUserRole;
import fr.shom.ping.properties.KeycloakProperties;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.keycloak.admin.client.CreatedResponseUtil;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import static fr.shom.ping.model.enums.ProUserRole.FUNCTIONAL_ADMIN;
import static fr.shom.ping.model.enums.UserCreationErrorMessage.fromKeycloakError;
import static java.util.Collections.singletonList;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.CREATED;

@Service
@RequiredArgsConstructor
@Slf4j
public class KeycloakService {
    /** PISAC: claves i18n (es.json / en.json) que el portal muestra tal cual. */
    public static final String PRO_USER_KEYCLOAK_ACCOUNT_NOT_FOUND = "message.error.api.pro-user-keycloak-account-not-found";
    public static final String PRO_USER_EMAIL_ALREADY_USED = "message.error.api.pro-user-email-already-used";
    public static final String ACTION_VERIFY_EMAIL = "VERIFY_EMAIL";
    public static final String ACTION_UPDATE_PASSWORD = "UPDATE_PASSWORD";

    private static final String WEB_CLIENT_ID = "ping-web";

    private final KeycloakProperties keycloakProperties;
    private final RealmResource publicRealmResource;

    @Value("${ping.portal-url}")
    private String portalUrl;

    @Qualifier("proRealmResource")
    private final RealmResource proRealmResource;

    public UUID createUser(CreatePublicUserDto user) {
        UserRepresentation userRepresentation = new UserRepresentation();
        userRepresentation.setUsername(user.getEmail());
        userRepresentation.setEmail(user.getEmail());
        userRepresentation.setEmailVerified(false);
        userRepresentation.setEnabled(true);
        userRepresentation.singleAttribute("locale", "es");
        userRepresentation.setRequiredActions(singletonList("VERIFY_EMAIL"));
        CredentialRepresentation credentialRepresentation = new CredentialRepresentation();
        credentialRepresentation.setType(CredentialRepresentation.PASSWORD);
        credentialRepresentation.setValue(user.getPassword());
        userRepresentation.setCredentials(singletonList(credentialRepresentation));
        Response response = publicRealmResource.users().create(userRepresentation);
        if (response.getStatus() != CREATED.value()) {
            KeycloakError keycloakError = response.readEntity(KeycloakError.class);
            throw new KeycloakUserCreationException(fromKeycloakError(keycloakError));
        }

        return UUID.fromString(CreatedResponseUtil.getCreatedId(response));
    }

    public UUID createUser(CreateProUserDto user) {
        UserRepresentation userRepresentation = new UserRepresentation();
        userRepresentation.setUsername(user.getEmail());
        userRepresentation.setEmail(user.getEmail());
        // PISAC (v1.0.5): nace con emailVerified=false y ambas acciones para verificar correo y definir clave en un único correo
        userRepresentation.setEmailVerified(false);
        userRepresentation.setEnabled(true);
        userRepresentation.singleAttribute("locale", "es");
        userRepresentation.setRequiredActions(List.of(ACTION_VERIFY_EMAIL, ACTION_UPDATE_PASSWORD));
        Response response = proRealmResource.users().create(userRepresentation);
        if (response.getStatus() != CREATED.value()) {
            KeycloakError keycloakError = response.readEntity(KeycloakError.class);
            throw new KeycloakUserCreationException(fromKeycloakError(keycloakError));
        }

        String keycloakId = CreatedResponseUtil.getCreatedId(response);

        String pingApiClientId = keycloakProperties.getProRealm().getApiClient().getClientId();
        ClientRepresentation pingApiClient = proRealmResource.clients()
            .findByClientId(pingApiClientId)
            .getFirst();
        RoleRepresentation roleRepresentation = proRealmResource.clients()
            .get(pingApiClient.getId())
            .roles()
            .get(user.getRole() == FUNCTIONAL_ADMIN ? keycloakProperties.getRoles().getFunctionalAdmin() : keycloakProperties.getRoles().getServiceUser())
            .toRepresentation();
        proRealmResource.users()
            .get(keycloakId)
            .roles()
            .clientLevel(pingApiClient.getId())
            .add(singletonList(roleRepresentation));

        try {
            proRealmResource.users()
                .get(keycloakId)
                .executeActionsEmail(WEB_CLIENT_ID, portalRedirectUri(), List.of(ACTION_VERIFY_EMAIL, ACTION_UPDATE_PASSWORD));
            log.info("Correo de verificacion y configuracion de contrasena enviado automaticamente al usuario profesional: {}", user.getEmail());
        } catch (Exception e) {
            log.error("No se pudo enviar el correo de configuracion de contrasena al usuario profesional {}: {}", user.getEmail(), e.getMessage());
        }

        return UUID.fromString(keycloakId);
    }

    public void deactivatePublicUser(UUID keycloakId) {
        setPublicUserEnabled(keycloakId, false);
    }

    public void activatePublicUser(UUID keycloakId) {
        setPublicUserEnabled(keycloakId, true);
    }

    private void setPublicUserEnabled(UUID keycloakId, boolean enabled) {
        setUserEnabled(publicRealmResource.users().get(keycloakId.toString()), enabled);
    }

    public void deactivateProUser(UUID keycloakId) {
        setProUserEnabled(keycloakId, false);
    }

    public void activateProUser(UUID keycloakId) {
        setProUserEnabled(keycloakId, true);
    }

    private void setProUserEnabled(UUID keycloakId, boolean enabled) {
        setUserEnabled(proRealmResource.users().get(keycloakId.toString()), enabled);
    }

    private void setUserEnabled(UserResource userResource, boolean enabled) {
        final UserRepresentation userRepresentation = userResource.toRepresentation();

        userRepresentation.setEnabled(enabled);
        userResource.update(userRepresentation);
    }

    /**
     * PISAC: id del usuario en el realm profesional. Si el {@code keycloak_id} guardado en PISAC ya no existe en Keycloak
     * (datos desincronizados, por ejemplo tras recrear Keycloak), se busca la cuenta por correo.
     *
     * @return el id vigente, o vacío si el usuario no tiene cuenta en Keycloak
     */
    public Optional<UUID> findProUserKeycloakId(UUID storedKeycloakId, String email) {
        if (storedKeycloakId != null) {
            try {
                proRealmResource.users().get(storedKeycloakId.toString()).toRepresentation();
                return Optional.of(storedKeycloakId);
            } catch (jakarta.ws.rs.NotFoundException e) {
                log.warn("El keycloak_id {} del usuario profesional {} no existe en Keycloak; se busca la cuenta por correo", storedKeycloakId, email);
            }
        }
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        return proRealmResource.users().searchByEmail(email, true).stream()
            .findFirst()
            .map(user -> UUID.fromString(user.getId()));
    }

    public void updateUserEmail(UUID keycloakId, String email) {
        UserResource userResource = proRealmResource.users().get(keycloakId.toString());

        UserRepresentation userRepresentation = userResource.toRepresentation();
        userRepresentation.setUsername(email);
        userRepresentation.setEmail(email);

        try {
            userResource.update(userRepresentation);
        } catch (jakarta.ws.rs.ClientErrorException e) {
            // PISAC: Keycloak responde 409 si el correo ya pertenece a otra cuenta; antes llegaba al portal como error 500
            if (e.getResponse() != null && e.getResponse().getStatus() == CONFLICT.value()) {
                throw new BadRequestException(PRO_USER_EMAIL_ALREADY_USED);
            }
            throw e;
        }
    }

    public void updateUserRole(UUID keycloakId, ProUserRole newRole) {
        String pingApiClientId = keycloakProperties.getProRealm().getApiClient().getClientId();
        ClientRepresentation pingApiClient = proRealmResource.clients()
            .findByClientId(pingApiClientId)
            .getFirst();

        // Delete previous roles
        List<RoleRepresentation> roleRepresentations = proRealmResource.users()
            .get(keycloakId.toString())
            .roles()
            .clientLevel(pingApiClient.getId())
            .listEffective();

        proRealmResource.users()
            .get(keycloakId.toString())
            .roles()
            .clientLevel(pingApiClient.getId())
            .remove(roleRepresentations);

        // Add new role
        RoleRepresentation roleRepresentation = proRealmResource.clients()
            .get(pingApiClient.getId())
            .roles()
            .get(newRole == FUNCTIONAL_ADMIN ? keycloakProperties.getRoles().getFunctionalAdmin() : keycloakProperties.getRoles().getServiceUser())
            .toRepresentation();

        proRealmResource.users()
            .get(keycloakId.toString())
            .roles()
            .clientLevel(pingApiClient.getId())
            .add(singletonList(roleRepresentation));
    }

    public void sendUpdatePasswordEmail(UUID keycloakId) {
        UserResource userResource = proRealmResource.users().get(keycloakId.toString());
        boolean includeVerifyEmail = false;
        try {
            UserRepresentation rep = userResource.toRepresentation();
            includeVerifyEmail = rep != null && !Boolean.TRUE.equals(rep.isEmailVerified());
            if (rep != null && (rep.getAttributes() == null || !rep.getAttributes().containsKey("locale"))) {
                rep.singleAttribute("locale", "es");
                userResource.update(rep);
            }
        } catch (Exception e) {
            log.warn("No se pudo asegurar locale es para usuario {}: {}", keycloakId, e.getMessage());
        }
        if (includeVerifyEmail) {
            userResource.executeActionsEmail(WEB_CLIENT_ID, portalRedirectUri(), List.of(ACTION_VERIFY_EMAIL, ACTION_UPDATE_PASSWORD));
        } else {
            executeUpdatePasswordAction(userResource);
        }
    }

    public void sendUpdatePasswordEmailPublicUser(UUID keycloakId) {
        UserResource userResource = publicRealmResource.users().get(keycloakId.toString());
        executeUpdatePasswordAction(userResource);
    }

    /**
     * PISAC: el enlace del correo de «definir contraseña» indica el cliente del portal y su dirección de retorno.
     * Sin ellos Keycloak no sabe a qué aplicación volver: al terminar, «Volver a la aplicación» y el inicio de sesión
     * siguiente llevaban a la consola de cuenta de Keycloak (/realms/ping-pro/account) en lugar de al portal.
     * La dirección debe estar entre las «Valid redirect URIs» del cliente ping-web en ambos realms.
     */
    private void executeUpdatePasswordAction(UserResource userResource) {
        userResource.executeActionsEmail(WEB_CLIENT_ID, portalRedirectUri(), singletonList("UPDATE_PASSWORD"));
    }

    private String portalRedirectUri() {
        return StringUtils.removeEnd(StringUtils.trimToEmpty(portalUrl), "/") + "/";
    }

    public void updateEmailPublicUser(PublicUser model, String newEmail) {
        UserResource userResource = publicRealmResource.users().get(model.getKeycloakId().toString());
        UserRepresentation userRepresentation = userResource.toRepresentation();
        userRepresentation.setEmail(newEmail);
        userRepresentation.setUsername(newEmail);
        userRepresentation.setEmailVerified(false);
        userRepresentation.setEnabled(true);
        userRepresentation.singleAttribute("locale", "es");
        userRepresentation.setRequiredActions(singletonList("VERIFY_EMAIL"));
        userResource.update(userRepresentation);
    }
}
