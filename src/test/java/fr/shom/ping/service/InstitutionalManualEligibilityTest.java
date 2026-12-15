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
import static fr.shom.ping.model.enums.MaritimeServiceType.SEMAPHORE;
import static fr.shom.ping.model.enums.MaritimeServiceType.SHOM_GEOGRAPHIC_AREA;
import static fr.shom.ping.model.enums.ProUserRole.FUNCTIONAL_ADMIN;
import static fr.shom.ping.model.enums.ProUserRole.SERVICE_USER;
import static org.assertj.core.api.Assertions.assertThat;

class InstitutionalManualEligibilityTest {

    private final InstitutionalManualEligibility eligibility = new InstitutionalManualEligibility();

    @ParameterizedTest
    @CsvSource({
        "INEA-Capitanía  Maracaibo, INEA, CAPTAINCY",
        "Capitanía de Puerto de La Guaira, , CAPTAINCY",
        "INEA Sede Central, Autoridad Acuática INEA, AUTHORITY",
        "CGUARD-Guardacostas Carúpano , Comando de Guardacostas, SEMAPHORE",
        "Estación Principal de Guardacostas La Guaira, , SEMAPHORE",
        "Comando de Guardacostas, Armada Bolivariana, AUTHORITY",
        "OCHINA-Subdelegación La Guaira, OCHINA, LIGHTHOUSES_AND_BEACONS",
        "OCHINA-Subdelegación Puerto  La Cruz, , LIGHTHOUSES_AND_BEACONS",
        "OCHINA-Subdelegación Pampatar, , LIGHTHOUSES_AND_BEACONS",
        "Subdelegación Maracaibo, OCHINA, AUTHORITY"
    })
    void returnsTrueForIneaCoastGuardAndOchinaServiceUsers(String name, String agency, MaritimeServiceType type) {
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
        "SHN - AN, SHN, NATIONAL_DELEGATED_COORDINATOR",
        "SHOMAR - AN, SHOMAR, NATIONAL_DELEGATED_COORDINATOR",
        "SHOMAR - Cartografía, SHOMAR, SHOM_GEOGRAPHIC_AREA",
        "SHN-EHPF, SHN, LIGHTHOUSES_AND_BEACONS",
        "SHOMAR-EHMCBO, SHOMAR, LIGHTHOUSES_AND_BEACONS",
        "SHN - Estación Hidrográfica Cumaná, , LIGHTHOUSES_AND_BEACONS",
        "Base Científica Naval Simón Bolívar, Armada Bolivariana, LIGHTHOUSES_AND_BEACONS",
        "Base Cientifica Naval, , LIGHTHOUSES_AND_BEACONS",
        "División de Balizamiento, SHOMAR - OCHINA, LIGHTHOUSES_AND_BEACONS",
        "Faros Genéricos Independientes, , LIGHTHOUSES_AND_BEACONS",
        "Autoridad Portuaria Externa, Bolipuertos, AUTHORITY"
    })
    void returnsFalseForShomarShnScientificBaseAndUnrelatedAgencies(String name, String agency, MaritimeServiceType type) {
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
