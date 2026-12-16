package fr.shom.ping.model.dto;

import java.time.Instant;
import java.util.List;

// PISAC (spec-005 §3.2.A): estado publico X.509 de los certificados S-100 y SECOM activos (omite KEYSTORE_PATH y claves privadas)
public record SecomCertificatesStatusDto(
    Instant checkedAtUtc,
    boolean keystoreAvailable,
    boolean embeddedTestKeystore,
    String configuredS100SigningAlgorithm,
    String configuredSecomSignatureAlgorithm,
    String errorCode,
    List<PublicCertificateSummaryDto> certificates
) {
}
