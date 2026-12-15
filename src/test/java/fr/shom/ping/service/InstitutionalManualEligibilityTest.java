package fr.shom.ping.service;

import fr.shom.ping.model.FunctionalAdmin;
import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.model.enums.MaritimeServiceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static fr.shom.ping.model.enums.MaritimeServiceType.AUTHORITY;
import static fr.shom.ping.model.enums.MaritimeServiceType.CAPTAINCY;
import static fr.shom.ping.model.enums.MaritimeServiceType.LIGHTHOUSES_AND_BEACONS;
import static fr.shom.ping.model.enums.MaritimeServiceType.NATIONAL_DELEGATED_COORDINATOR;
import static fr.shom.ping.model.enums.MaritimeServiceType.OLD_USERS;
import static fr.shom.ping.model.enums.MaritimeServiceType.SEMAPHORE;
import static fr.shom.ping.model.enums.MaritimeServiceType.SHOM_GEOGRAPHIC_AREA;
import static fr.shom.ping.model.enums.ProUserRole.FUNCTIONAL_ADMIN;
import static fr.shom.ping.model.enums.ProUserRole.SERVICE_USER;
import static org.assertj.core.api.Assertions.assertThat;

class InstitutionalManualEligibilityTest {

    private final InstitutionalManualEligibility eligibility = new InstitutionalManualEligibility();

    @ParameterizedTest
    @CsvSource({
        "INEA-Capitanía Apure, SHOMAR, CAPTAINCY",
        "INEA-Capitanía  Maracaibo, SHOMAR, CAPTAINCY",
        "Capitanía de Puerto de La Guaira, SHOMAR, CAPTAINCY",
        "INEA Sede Central, SHOMAR, AUTHORITY",
        "CGUARD-Guardacostas La Guaira, SHOMAR, SEMAPHORE",
        "CGUARD-Guardacostas Carúpano , SHOMAR, SEMAPHORE",
        "Estación Principal de Guardacostas La Guaira, SHOMAR, SEMAPHORE",
        "Comando de Guardacostas, SHOMAR, AUTHORITY",
        "OCHINA-Subdelegación La Guaira, SHOMAR, LIGHTHOUSES_AND_BEACONS",
        "OCHINA-Subdelegación Puerto  La Cruz, SHOMAR, LIGHTHOUSES_AND_BEACONS",
        "OCHINA-Subdelegación Pampatar, , LIGHTHOUSES_AND_BEACONS"
    })
    void returnsTrueForIneaCoastGuardAndOchinaEvenWhenProductionAgencyIsShomar(
        String name, String agency, MaritimeServiceType type) {
        MaritimeService ms = MaritimeService.builder()
            .name(name)
            .productionAgency(agency)
            .type(type)
            .build();
        ServiceUser user = ServiceUser.builder()
            .role(SERVICE_USER)
            .service(ms)
            .build();

        assertThat(eligibility.isEligible(user)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "SHOMAR - AN, SHOMAR, NATIONAL_DELEGATED_COORDINATOR",
        "SHN - AN, SHN, NATIONAL_DELEGATED_COORDINATOR",
        "SHOMAR - Cartografía, SHOMAR, SHOM_GEOGRAPHIC_AREA",
        "SHOMAR-Estación Hidrográfica Pampatar, SHOMAR, LIGHTHOUSES_AND_BEACONS",
        "SHOMAR-Base Científico Naval Simón Bolívar, SHOMAR, LIGHTHOUSES_AND_BEACONS",
        "SHN-EHPF, SHN, LIGHTHOUSES_AND_BEACONS",
        "Base Científica Naval Simón Bolívar, Armada Bolivariana, LIGHTHOUSES_AND_BEACONS",
        "Usuarios antiguos, , OLD_USERS",
        "Usuarios antiguos, OCHINA, OLD_USERS",
        "Faros Genéricos Independientes, OCHINA, LIGHTHOUSES_AND_BEACONS",
        "Autoridad Portuaria Externa, INEA, AUTHORITY"
    })
    void returnsFalseForShomarShnScientificBaseOldUsersAndAgencyOnlyMatches(
        String name, String agency, MaritimeServiceType type) {
        MaritimeService ms = MaritimeService.builder()
            .name(name)
            .productionAgency(agency)
            .type(type)
            .build();
        ServiceUser user = ServiceUser.builder()
            .role(SERVICE_USER)
            .service(ms)
            .build();

        assertThat(eligibility.isEligible(user)).isFalse();
    }

    @Test
    void returnsFalseForFunctionalAdminAndNullInputs() {
        FunctionalAdmin admin = FunctionalAdmin.builder()
            .role(FUNCTIONAL_ADMIN)
            .email("functional-admin@shn.gob.ve")
            .build();

        assertThat(eligibility.isEligible((ServiceUser) null)).isFalse();
        assertThat(eligibility.isEligible((MaritimeService) null)).isFalse();
        assertThat(eligibility.isEligible(admin)).isFalse();
        assertThat(eligibility.isEligible(ServiceUser.builder().role(SERVICE_USER).service(null).build())).isFalse();
    }
}
