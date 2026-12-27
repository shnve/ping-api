package fr.shom.ping.model.dto;

import fr.shom.ping.model.enums.DistributionEventType;
import java.time.Instant;
import java.util.UUID;

// PISAC (spec-009 §5.1): evento interno post-commit para despacho asincrono de adjuntos PDF / S-124 en ingles
public record WarningDistributionEvent(
    UUID warningId,
    DistributionEventType eventType,
    Instant occurredAtUtc
) {}
