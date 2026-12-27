package fr.shom.ping.model.dto;

import java.util.UUID;

// PISAC (spec-005 §3.2.B): detalle sanitizado de un paquete S-124 con fallo aislado durante una re-firma masiva
public record ResignFailureItemDto(
    UUID warningId,
    String warningFullNumber,
    String language,
    String datasetIdentifier,
    String errorCode,
    String errorSummary
) {
}
