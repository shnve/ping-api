package fr.shom.ping.model.dto;

import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

// PISAC (spec-009 §4.3): DTO de lectura administrativa de un destinatario de distribucion automatica
public record DistributionRecipientDto(
    UUID id,
    String name,
    String email,
    DistributionDeliveryFormat deliveryFormat,
    boolean active,
    List<DistributionSerieOptionDto> series,
    Instant createdAtUtc,
    Instant updatedAtUtc,
    String createdBy,
    String updatedBy
) {
    public static DistributionRecipientDto fromEntity(DistributionRecipient entity) {
        final List<DistributionSerieOptionDto> mappedSeries = entity.getSeries() == null
            ? List.of()
            : entity.getSeries().stream()
                .sorted(Comparator.comparing(s -> s.getName() != null ? s.getName() : "", String.CASE_INSENSITIVE_ORDER))
                .map(DistributionSerieOptionDto::fromSerie)
                .toList();

        return new DistributionRecipientDto(
            entity.getId(),
            entity.getName(),
            entity.getEmail(),
            entity.getDeliveryFormat(),
            entity.isActive(),
            mappedSeries,
            entity.getCreatedAtUtc(),
            entity.getUpdatedAtUtc(),
            entity.getCreatedBy(),
            entity.getUpdatedBy()
        );
    }
}
