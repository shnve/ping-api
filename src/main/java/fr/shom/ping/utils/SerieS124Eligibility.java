package fr.shom.ping.utils;

import fr.shom.ping.model.MaritimeService;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.enums.GlobalWarningType;
import org.apache.commons.lang3.StringUtils;

// PISAC (spec-009 §4.1): predicado canonico de elegibilidad S-124 en ingles por Serie y Warning
public final class SerieS124Eligibility {

    private SerieS124Eligibility() {
    }

    /**
     * Una serie genera paquete Exchange Set S-124 en ingles (.ZIP) si y solo si:
     * 1) su organismo es productor S-124 con codigo OHI definido,
     * 2) la serie tiene identificador S-124 no vacio,
     * 3) el tipo pertenece al grupo WARNING (excluye Escenario B: Avisos a los Navegantes), y
     * 4) el ingles ("en") figura entre sus idiomas obligatorios.
     */
    public static boolean isEnglishS124Capable(Serie serie) {
        if (serie == null || serie.getType() == null || serie.getType().getGlobalWarningType() != GlobalWarningType.WARNING) {
            return false;
        }
        final MaritimeService service = serie.getMaritimeService();
        if (service == null || !service.isS124DataProducer() || StringUtils.isBlank(service.getIhoProducerCode())) {
            return false;
        }
        if (StringUtils.isBlank(serie.getS124Identifier())) {
            return false;
        }
        return serie.getMandatoryLanguages() != null
            && serie.getMandatoryLanguages().contains(S124DownloadUtil.DOWNLOAD_LANGUAGE);
    }

    public static boolean isEnglishS124Capable(Warning warning) {
        return warning != null
            && S124DownloadUtil.isS124Producible(warning)
            && StringUtils.isNotBlank(warning.getMaritimeServiceihoProducerCode())
            && warning.getSerie() != null
            && warning.getSerie().getMandatoryLanguages() != null
            && warning.getSerie().getMandatoryLanguages().contains(S124DownloadUtil.DOWNLOAD_LANGUAGE);
    }
}
