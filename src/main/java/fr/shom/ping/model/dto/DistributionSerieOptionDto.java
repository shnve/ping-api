package fr.shom.ping.model.dto;

import fr.shom.ping.model.Serie;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.utils.SerieS124Eligibility;
import java.util.UUID;

// PISAC (spec-009 §4.2): resumen de serie con bandera canonica de capacidad S-124 en ingles
public record DistributionSerieOptionDto(
    UUID id,
    String name,
    String internationalName,
    SerieType type,
    boolean englishS124Capable
) {
    public static DistributionSerieOptionDto fromSerie(Serie serie) {
        return new DistributionSerieOptionDto(
            serie.getId(),
            serie.getName(),
            serie.getInternationalName(),
            serie.getType(),
            SerieS124Eligibility.isEnglishS124Capable(serie)
        );
    }
}
