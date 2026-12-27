package fr.shom.ping.model.dto;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

// PISAC (spec-009 §4.2): cuerpo de activacion/desactivacion rapida de un destinatario
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DistributionRecipientActivePatchDto {

    @NotNull(message = "distribution.recipient.active-required")
    private Boolean active;
}
