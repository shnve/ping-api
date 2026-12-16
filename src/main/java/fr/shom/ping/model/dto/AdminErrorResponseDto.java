package fr.shom.ping.model.dto;

import java.time.Instant;

// PISAC (spec-005 §3.2.D): respuesta JSON opaca con clave i18n simbolica inmune a server.error.include-message=never
public record AdminErrorResponseDto(
    Instant timestampUtc,
    int status,
    String code,
    String message
) {
}
