package fr.shom.ping.service;

import fr.shom.ping.model.EmailToSend;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.ProUser;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.model.dto.CreateServiceUserDto;
import fr.shom.ping.model.enums.UserTitle;
import fr.shom.ping.properties.KeycloakProperties;
import fr.shom.ping.properties.UserManualProperties;
import fr.shom.ping.repository.ProUserRepository;
import fr.shom.ping.repository.ServiceUserRepository;
import fr.shom.ping.repository.UserRepository;
import fr.shom.ping.service.email.PisacEmailTemplate;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.ClientsResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.RoleMappingResource;
import org.keycloak.admin.client.resource.RoleResource;
import org.keycloak.admin.client.resource.RoleScopeResource;
import org.keycloak.admin.client.resource.RolesResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.Resource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.validation.BeanPropertyBindingResult;

import static fr.shom.ping.model.enums.MaritimeServiceType.CAPTAINCY;
import static fr.shom.ping.model.enums.MaritimeServiceType.LIGHTHOUSES_AND_BEACONS;
import static fr.shom.ping.model.enums.MaritimeServiceType.NATIONAL_DELEGATED_COORDINATOR;
import static fr.shom.ping.model.enums.ProUserRole.SERVICE_USER;
import static fr.shom.ping.model.enums.ServiceRole.SERVICE_OPERATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserManualOnboardingServiceTest {

    @Test
    void disabledPropertySkipsDatabaseKeycloakAndSmtp() {
        UserManualProperties props = UserManualProperties.builder().enabled(false).build();
        ServiceUserRepository repository = mock(ServiceUserRepository.class);
        RealmResource proRealm = mock(RealmResource.class);
        SmtpEmailService smtp = mock(SmtpEmailService.class);

        UserManualOnboardingService onboardingService =
            new UserManualOnboardingService(props, repository, proRealm, smtp);

        onboardingService.processPendingDeliveries();

        verifyNoInteractions(repository, proRealm, smtp);
    }

    @Test
    void doesNotSendWhenEmailIsUnverifiedOrRequiredActionsStillPending() {
        UserManualProperties props = UserManualProperties.builder().enabled(true).build();
        ServiceUserRepository repository = mock(ServiceUserRepository.class);
        RealmResource proRealm = mock(RealmResource.class);
        UsersResource usersResource = mock(UsersResource.class);
        SmtpEmailService smtp = mock(SmtpEmailService.class);

        UUID kcIdUnverified = UUID.randomUUID();
        ServiceUser unverifiedUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(kcIdUnverified)
            .email("capitania@inea.gob.ve")
            .firstname("Carlos")
            .lastname("Méndez")
            .manualDeliveryPending(true)
            .build();

        UUID kcIdPasswordPending = UUID.randomUUID();
        ServiceUser passwordPendingUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(kcIdPasswordPending)
            .email("estacion@guardacostas.mil.ve")
            .firstname("Luis")
            .lastname("Rivas")
            .manualDeliveryPending(true)
            .build();

        when(repository.findAllPendingManualDelivery()).thenReturn(List.of(unverifiedUser, passwordPendingUser));
        when(proRealm.users()).thenReturn(usersResource);

        UserResource ur1 = mock(UserResource.class);
        UserRepresentation rep1 = new UserRepresentation();
        rep1.setEmailVerified(false);
        rep1.setRequiredActions(List.of("VERIFY_EMAIL", "UPDATE_PASSWORD"));
        when(usersResource.get(kcIdUnverified.toString())).thenReturn(ur1);
        when(ur1.toRepresentation()).thenReturn(rep1);

        UserResource ur2 = mock(UserResource.class);
        UserRepresentation rep2 = new UserRepresentation();
        rep2.setEmailVerified(true);
        rep2.setRequiredActions(List.of("UPDATE_PASSWORD"));
        when(usersResource.get(kcIdPasswordPending.toString())).thenReturn(ur2);
        when(ur2.toRepresentation()).thenReturn(rep2);

        UserManualOnboardingService onboardingService =
            new UserManualOnboardingService(props, repository, proRealm, smtp);

        onboardingService.processPendingDeliveries();

        verifyNoInteractions(smtp);
        verify(repository, never()).save(any());
        assertThat(unverifiedUser.isManualDeliveryPending()).isTrue();
        assertThat(unverifiedUser.getManualSentAt()).isNull();
        assertThat(passwordPendingUser.isManualDeliveryPending()).isTrue();
        assertThat(passwordPendingUser.getManualSentAt()).isNull();
    }

    @Test
    void sendsManualOnceWithSubscriptionInstructionsWhenEmailVerifiedAndMarksDelivered() {
        UserManualProperties props = UserManualProperties.builder().enabled(true).build();
        ServiceUserRepository repository = mock(ServiceUserRepository.class);
        RealmResource proRealm = mock(RealmResource.class);
        UsersResource usersResource = mock(UsersResource.class);
        UserResource userResource = mock(UserResource.class);
        SmtpEmailService smtp = mock(SmtpEmailService.class);

        UUID kcId = UUID.randomUUID();
        ServiceUser verifiedUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(kcId)
            .email("operador@ochina.gob.ve")
            .firstname("María")
            .lastname("Gómez")
            .manualDeliveryPending(true)
            .build();

        UserRepresentation rep = new UserRepresentation();
        rep.setEmailVerified(true);
        rep.setRequiredActions(Collections.emptyList());

        when(repository.findAllPendingManualDelivery()).thenReturn(List.of(verifiedUser));
        when(proRealm.users()).thenReturn(usersResource);
        when(usersResource.get(kcId.toString())).thenReturn(userResource);
        when(userResource.toRepresentation()).thenReturn(rep);
        when(smtp.sendEmailWithAttachment(any(EmailToSend.class), any(String.class), any(Resource.class), eq("application/pdf")))
            .thenReturn(true);

        UserManualOnboardingService onboardingService =
            new UserManualOnboardingService(props, repository, proRealm, smtp);

        onboardingService.processPendingDeliveries();

        ArgumentCaptor<EmailToSend> emailCaptor = ArgumentCaptor.forClass(EmailToSend.class);
        ArgumentCaptor<String> filenameCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Resource> resourceCaptor = ArgumentCaptor.forClass(Resource.class);

        verify(smtp, times(1)).sendEmailWithAttachment(
            emailCaptor.capture(), filenameCaptor.capture(), resourceCaptor.capture(), eq("application/pdf"));

        EmailToSend sentEmail = emailCaptor.getValue();
        assertThat(sentEmail.getRecipients()).isEqualTo("operador@ochina.gob.ve");
        assertThat(sentEmail.getSubject())
            .isEqualTo("PISAC - SHOMAR: Manual de Usuario Institucional y configuración de alertas");
        assertThat(filenameCaptor.getValue()).isEqualTo("Manual_Usuario_Institucional_PISAC_SHOMAR.pdf");
        assertThat(resourceCaptor.getValue().exists()).isTrue();

        assertThat(sentEmail.getBody()).contains("shnayunav@shn.gob.ve");

        PisacEmailTemplate emailTemplate = new PisacEmailTemplate();
        String sanitizedBody = emailTemplate.sanitizeContent(sentEmail.getBody());
        assertThat(sanitizedBody)
            .contains("María Gómez")
            .contains("Plataforma de Información de Seguridad Acuática (PISAC)")
            .contains("Manual de Usuario para Organismos Asociados")
            .contains("Mis suscripciones")
            .contains("Advertencias y avisos")
            .contains("Crear nueva suscripción")
            .contains("¿Activar notificaciones por correo?")
            .contains("Sección 6")
            .contains("en vigencia")
            .contains("shnayunav&#64;shn.gob.ve");

        String plainText = emailTemplate.renderText(sentEmail.getSubject(), sanitizedBody);
        assertThat(plainText)
            .contains("Mis suscripciones → Advertencias y avisos → Crear nueva suscripción")
            .contains("shnayunav@shn.gob.ve");

        assertThat(verifiedUser.isManualDeliveryPending()).isFalse();
        assertThat(verifiedUser.getManualSentAt()).isNotNull();
        verify(repository, times(1)).save(verifiedUser);
    }

    @Test
    void smtpFailureKeepsManualDeliveryPendingTrueAndManualSentAtNull() {
        UserManualProperties props = UserManualProperties.builder().enabled(true).build();
        ServiceUserRepository repository = mock(ServiceUserRepository.class);
        RealmResource proRealm = mock(RealmResource.class);
        UsersResource usersResource = mock(UsersResource.class);
        UserResource userResource = mock(UserResource.class);
        SmtpEmailService smtp = mock(SmtpEmailService.class);

        UUID kcId = UUID.randomUUID();
        ServiceUser verifiedUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(kcId)
            .email("capitania@inea.gob.ve")
            .firstname("Pedro")
            .lastname("Salazar")
            .manualDeliveryPending(true)
            .build();

        UserRepresentation rep = new UserRepresentation();
        rep.setEmailVerified(true);
        rep.setRequiredActions(Collections.emptyList());

        when(repository.findAllPendingManualDelivery()).thenReturn(List.of(verifiedUser));
        when(proRealm.users()).thenReturn(usersResource);
        when(usersResource.get(kcId.toString())).thenReturn(userResource);
        when(userResource.toRepresentation()).thenReturn(rep);
        when(smtp.sendEmailWithAttachment(any(), any(), any(), any())).thenReturn(false);

        UserManualOnboardingService onboardingService =
            new UserManualOnboardingService(props, repository, proRealm, smtp);

        onboardingService.processPendingDeliveries();

        assertThat(verifiedUser.isManualDeliveryPending()).isTrue();
        assertThat(verifiedUser.getManualSentAt()).isNull();
        verify(repository, never()).save(any());
    }

    @Test
    void notFoundInKeycloakForFirstUserDoesNotAbortSecondUserInBatch() {
        UserManualProperties props = UserManualProperties.builder().enabled(true).build();
        ServiceUserRepository repository = mock(ServiceUserRepository.class);
        RealmResource proRealm = mock(RealmResource.class);
        UsersResource usersResource = mock(UsersResource.class);
        SmtpEmailService smtp = mock(SmtpEmailService.class);

        UUID missingKcId = UUID.randomUUID();
        ServiceUser missingUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(missingKcId)
            .email("ausente@inea.gob.ve")
            .manualDeliveryPending(true)
            .build();

        UUID okKcId = UUID.randomUUID();
        ServiceUser okUser = ServiceUser.builder()
            .id(UUID.randomUUID())
            .keycloakId(okKcId)
            .email("activo@ochina.gob.ve")
            .manualDeliveryPending(true)
            .build();

        when(repository.findAllPendingManualDelivery()).thenReturn(List.of(missingUser, okUser));
        when(proRealm.users()).thenReturn(usersResource);

        UserResource missingResource = mock(UserResource.class);
        when(usersResource.get(missingKcId.toString())).thenReturn(missingResource);
        when(missingResource.toRepresentation()).thenThrow(new jakarta.ws.rs.NotFoundException("404 Not Found"));

        UserResource okResource = mock(UserResource.class);
        UserRepresentation okRep = new UserRepresentation();
        okRep.setEmailVerified(true);
        okRep.setRequiredActions(Collections.emptyList());
        when(usersResource.get(okKcId.toString())).thenReturn(okResource);
        when(okResource.toRepresentation()).thenReturn(okRep);

        when(smtp.sendEmailWithAttachment(any(), any(), any(), any())).thenReturn(true);

        UserManualOnboardingService onboardingService =
            new UserManualOnboardingService(props, repository, proRealm, smtp);

        onboardingService.processPendingDeliveries();

        assertThat(missingUser.isManualDeliveryPending()).isTrue();
        assertThat(missingUser.getManualSentAt()).isNull();
        assertThat(okUser.isManualDeliveryPending()).isFalse();
        assertThat(okUser.getManualSentAt()).isNotNull();
        verify(repository, times(1)).save(okUser);
    }

    @Test
    void proUserServiceMarksPendingOnlyForEligibleOrganismsAndKeycloakSendsSingleCombinedEmail() throws Exception {
        // 1. Verificar KeycloakService.createUser(CreateProUserDto): emailVerified=false + VERIFY_EMAIL & UPDATE_PASSWORD en 1 correo
        KeycloakProperties kcProps = new KeycloakProperties();
        KeycloakProperties.Realm proRealmProps = new KeycloakProperties.Realm();
        KeycloakProperties.Client apiClientProps = new KeycloakProperties.Client();
        apiClientProps.setClientId("ping-api");
        proRealmProps.setApiClient(apiClientProps);
        kcProps.setProRealm(proRealmProps);
        KeycloakProperties.KeycloakRoles rolesProps = new KeycloakProperties.KeycloakRoles();
        rolesProps.setFunctionalAdmin("functional-admin");
        rolesProps.setServiceUser("service-user");
        kcProps.setRoles(rolesProps);

        RealmResource publicRealm = mock(RealmResource.class);
        RealmResource proRealm = mock(RealmResource.class);
        UsersResource usersResource = mock(UsersResource.class);
        UserResource createdUserResource = mock(UserResource.class);
        ClientsResource clientsResource = mock(ClientsResource.class);
        ClientResource clientResource = mock(ClientResource.class);
        RolesResource rolesResource = mock(RolesResource.class);
        RoleResource roleResource = mock(RoleResource.class);
        RoleMappingResource roleMappingResource = mock(RoleMappingResource.class);
        RoleScopeResource roleScopeResource = mock(RoleScopeResource.class);

        UUID createdKcId = UUID.randomUUID();
        Response createdResponse = Response.created(URI.create("http://localhost:8180/auth/admin/realms/ping-pro/users/" + createdKcId)).build();

        when(proRealm.users()).thenReturn(usersResource);
        when(usersResource.create(any(UserRepresentation.class))).thenReturn(createdResponse);
        when(usersResource.get(createdKcId.toString())).thenReturn(createdUserResource);

        ClientRepresentation clientRep = new ClientRepresentation();
        clientRep.setId("client-uuid");
        when(proRealm.clients()).thenReturn(clientsResource);
        when(clientsResource.findByClientId("ping-api")).thenReturn(List.of(clientRep));
        when(clientsResource.get("client-uuid")).thenReturn(clientResource);
        when(clientResource.roles()).thenReturn(rolesResource);
        when(rolesResource.get("service-user")).thenReturn(roleResource);
        when(roleResource.toRepresentation()).thenReturn(new RoleRepresentation());
        when(createdUserResource.roles()).thenReturn(roleMappingResource);
        when(roleMappingResource.clientLevel("client-uuid")).thenReturn(roleScopeResource);

        KeycloakService keycloakService = new KeycloakService(kcProps, publicRealm, proRealm);
        ReflectionTestUtils.setField(keycloakService, "portalUrl", "https://pisac.shn.gob.ve");

        UUID ineaServiceId = UUID.randomUUID();
        CreateServiceUserDto ineaDto = CreateServiceUserDto.builder()
            .title(UserTitle.MR)
            .firstname("Rafael")
            .lastname("Urdaneta")
            .email("r.urdaneta@inea.gob.ve")
            .role(SERVICE_USER)
            .serviceId(ineaServiceId)
            .serviceRole(SERVICE_OPERATOR)
            .phoneNumbers(Collections.emptyList())
            .build();

        UUID returnedKcId = keycloakService.createUser(ineaDto);
        assertThat(returnedKcId).isEqualTo(createdKcId);

        ArgumentCaptor<UserRepresentation> userRepCaptor = ArgumentCaptor.forClass(UserRepresentation.class);
        verify(usersResource).create(userRepCaptor.capture());
        assertThat(userRepCaptor.getValue().isEmailVerified()).isFalse();
        assertThat(userRepCaptor.getValue().getRequiredActions())
            .containsExactly("VERIFY_EMAIL", "UPDATE_PASSWORD");
        verify(createdUserResource, times(1)).executeActionsEmail(
            eq("ping-web"), eq("https://pisac.shn.gob.ve/"), eq(List.of("VERIFY_EMAIL", "UPDATE_PASSWORD")));

        // 2. Verificar ProUserService.create: marca manualDeliveryPending=true para INEA y false para SHOMAR - AN
        ProUserRepository proUserRepo = mock(ProUserRepository.class);
        KeycloakService mockedKcService = mock(KeycloakService.class);
        ServiceUserRepository serviceUserRepo = mock(ServiceUserRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        AreaService areaService = mock(AreaService.class);
        MaritimeServiceService maritimeServiceService = mock(MaritimeServiceService.class);

        when(mockedKcService.createUser(any(CreateServiceUserDto.class))).thenReturn(UUID.randomUUID());
        when(userRepo.countAllExistingUsersWithEmail(any())).thenReturn(0L);

        UUID shomarServiceId = UUID.randomUUID();
        UUID shnStationServiceId = UUID.randomUUID();
        when(maritimeServiceService.findById(ineaServiceId)).thenReturn(
            MaritimeService.builder().id(ineaServiceId).name("INEA-Capitanía Maracaibo").type(CAPTAINCY).build());
        when(maritimeServiceService.findById(shomarServiceId)).thenReturn(
            MaritimeService.builder().id(shomarServiceId).name("SHOMAR - AN").type(NATIONAL_DELEGATED_COORDINATOR).build());
        when(maritimeServiceService.findById(shnStationServiceId)).thenReturn(
            MaritimeService.builder().id(shnStationServiceId).name("SHN-EHPF").type(LIGHTHOUSES_AND_BEACONS).build());

        ProUserService proUserService = new ProUserService(
            proUserRepo, mockedKcService, serviceUserRepo, userRepo, areaService, maritimeServiceService, null,
            UserManualProperties.builder().enabled(true).build(), new InstitutionalManualEligibility());

        proUserService.create(ineaDto, new BeanPropertyBindingResult(ineaDto, "user"));

        CreateServiceUserDto shomarDto = CreateServiceUserDto.builder()
            .title(UserTitle.MR)
            .firstname("Operador")
            .lastname("SHOMAR")
            .email("op@shn.gob.ve")
            .role(SERVICE_USER)
            .serviceId(shomarServiceId)
            .serviceRole(SERVICE_OPERATOR)
            .phoneNumbers(Collections.emptyList())
            .build();
        proUserService.create(shomarDto, new BeanPropertyBindingResult(shomarDto, "user"));

        CreateServiceUserDto shnStationDto = CreateServiceUserDto.builder()
            .title(UserTitle.MR)
            .firstname("Estacion")
            .lastname("Hidrografica")
            .email("ehpf@shn.gob.ve")
            .role(SERVICE_USER)
            .serviceId(shnStationServiceId)
            .serviceRole(SERVICE_OPERATOR)
            .phoneNumbers(Collections.emptyList())
            .build();
        proUserService.create(shnStationDto, new BeanPropertyBindingResult(shnStationDto, "user"));

        ArgumentCaptor<ProUser> savedUsers = ArgumentCaptor.forClass(ProUser.class);
        verify(proUserRepo, times(3)).save(savedUsers.capture());

        assertThat(savedUsers.getAllValues().get(0).isManualDeliveryPending()).isTrue();
        assertThat(savedUsers.getAllValues().get(1).isManualDeliveryPending()).isFalse();
        assertThat(savedUsers.getAllValues().get(2).isManualDeliveryPending()).isFalse();
    }
}
