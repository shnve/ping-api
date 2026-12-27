package fr.shom.ping.model.dto;

import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.validation.NoHtml;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

// PISAC (spec-009 §4.3): cuerpo de creacion/edicion de destinatario de distribucion automatica
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DistributionRecipientUpsertDto {

    @NotBlank(message = "distribution.recipient.name-required")
    @Size(max = 200, message = "distribution.recipient.name-too-long")
    @NoHtml
    private String name;

    @NotBlank(message = "distribution.recipient.email-required")
    @Size(max = 255, message = "distribution.recipient.email-too-long")
    @NoHtml
    private String email;

    @NotNull(message = "distribution.recipient.format-required")
    private DistributionDeliveryFormat deliveryFormat;

    private Boolean active;

    @NotEmpty(message = "distribution.recipient.series-required")
    @Size(max = 50, message = "distribution.recipient.series-too-many")
    private Set<@NotNull UUID> serieIds;
}
