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
 * <p>Excluye explícitamente cualquier organismo del propio SHOMAR / SHN o Base Científica Naval (incluso cuando en
 * base de datos conserve temporalmente el tipo {@code LIGHTHOUSES_AND_BEACONS}).</p>
 */
@Component
public class InstitutionalManualEligibility {

    private static final Pattern COMBINING_DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern SHOMAR_INTERNAL_TOKEN = Pattern.compile("(?<![A-Z0-9])(SHN|SHOMAR)(?![A-Z0-9])");
    private static final Pattern OCHINA_TOKEN = Pattern.compile("(?<![A-Z0-9])OCHINA(?![A-Z0-9])");
    private static final Pattern INEA_TOKEN = Pattern.compile("(?<![A-Z0-9])INEA(?![A-Z0-9])");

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
        final String normalizedAgency = normalizeForMatch(service.getProductionAgency());
        final MaritimeServiceType type = service.getType();

        // PISAC: exclusión explícita de dependencias propias de SHN / SHOMAR y Base Científica Naval
        if (isExcludedShomarInternal(normalizedName) || isExcludedShomarInternal(normalizedAgency)) {
            return false;
        }

        // 1. INEA: Capitanías de Puerto (type == CAPTAINCY) o mención explícita de INEA en nombre / agencia
        if (type == CAPTAINCY || containsInea(normalizedName) || containsInea(normalizedAgency)) {
            return true;
        }

        // 2. Guardacostas: Estaciones/Comandos de Guardacostas (type == SEMAPHORE) o GUARDACOSTAS / CGUARD
        if (type == SEMAPHORE || containsCoastGuard(normalizedName) || containsCoastGuard(normalizedAgency)) {
            return true;
        }

        // 3. OCHINA: mención explícita de OCHINA en nombre o agencia de producción
        return containsOchina(normalizedName) || containsOchina(normalizedAgency);
    }

    private static boolean isExcludedShomarInternal(String normalizedText) {
        if (StringUtils.isBlank(normalizedText)) {
            return false;
        }
        return SHOMAR_INTERNAL_TOKEN.matcher(normalizedText).find()
            || normalizedText.contains("BASE CIENT");
    }

    private static boolean containsInea(String normalizedText) {
        return StringUtils.isNotBlank(normalizedText) && INEA_TOKEN.matcher(normalizedText).find();
    }

    private static boolean containsCoastGuard(String normalizedText) {
        return StringUtils.isNotBlank(normalizedText)
            && (normalizedText.contains("GUARDACOSTAS") || normalizedText.contains("CGUARD"));
    }

    private static boolean containsOchina(String normalizedText) {
        return StringUtils.isNotBlank(normalizedText) && OCHINA_TOKEN.matcher(normalizedText).find();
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
