package fr.shom.ping.service;

import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.ProUser;
import fr.shom.ping.model.ServiceUser;
import fr.shom.ping.model.enums.MaritimeServiceType;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import static fr.shom.ping.model.enums.MaritimeServiceType.CAPTAINCY;
import static fr.shom.ping.model.enums.MaritimeServiceType.SEMAPHORE;

/**
 * PISAC: determina si un usuario institucional ({@link ServiceUser}) pertenece a uno de los tres organismos
 * asociados destinatarios del Manual de Usuario Institucional (<b>OCHINA</b>, <b>Guardacostas</b> o <b>INEA</b>).
 *
 * <p>Evalúa exclusivamente {@code name} y {@code type} del {@link MaritimeService} (ignorando {@code productionAgency},
 * ya que en base de datos los organismos asociados traen {@code production_agency = 'SHOMAR'}). Excluye explícitamente
 * cualquier dependencia cuyo {@code name} contenga {@code SHOMAR}, {@code SHN} o {@code BASE CIENT}.</p>
 */
@Component
public class InstitutionalManualEligibility {

    private static final Pattern COMBINING_DIACRITICS = Pattern.compile("\\p{M}+");

    public boolean isEligible(ProUser proUser) {
        if (!(proUser instanceof ServiceUser serviceUser)) {
            return false;
        }
        return isEligible(serviceUser.getService());
    }

    public boolean isEligible(MaritimeService service) {
        if (service == null) {
            return false;
        }

        final String normalizedName = normalizeForMatch(service.getName());
        final MaritimeServiceType type = service.getType();

        // PISAC: exclusión explícita por nombre de dependencias propias de SHOMAR / SHN y Base Científico Naval
        if (isExcludedShomarInternalName(normalizedName)) {
            return false;
        }

        // 1. INEA: Capitanías de Puerto (type == CAPTAINCY) o nombre con INEA
        if (type == CAPTAINCY || normalizedName.contains("INEA")) {
            return true;
        }

        // 2. Guardacostas: Estaciones/Comandos de Guardacostas (type == SEMAPHORE) o nombre con GUARDACOSTAS / CGUARD
        if (type == SEMAPHORE || normalizedName.contains("GUARDACOSTAS") || normalizedName.contains("CGUARD")) {
            return true;
        }

        // 3. OCHINA: nombre con OCHINA
        return normalizedName.contains("OCHINA");
    }

    private static boolean isExcludedShomarInternalName(String normalizedName) {
        if (StringUtils.isBlank(normalizedName)) {
            return false;
        }
        return normalizedName.contains("SHOMAR")
            || normalizedName.contains("SHN")
            || normalizedName.contains("BASE CIENT");
    }

    static String normalizeForMatch(String value) {
        if (StringUtils.isBlank(value)) {
            return "";
        }
        final String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD);
        return COMBINING_DIACRITICS.matcher(decomposed)
            .replaceAll("")
            .toUpperCase(Locale.ROOT)
            .trim();
    }
}
