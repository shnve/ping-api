package fr.shom.ping.model.dto;

import fr.shom.ping.model.enums.CertificateValidityStatus;
import java.time.Instant;

// PISAC (spec-005 §3.2.A): metadatos estrictamente publicos X.509 de un certificado en el almacen activo (cero rutas o secretos)
public record PublicCertificateSummaryDto(
    String role,
    String alias,
    boolean present,
    String subjectDn,
    String issuerDn,
    String serialNumberHex,
    Instant notBeforeUtc,
    Instant notAfterUtc,
    String signatureAlgorithm,
    String publicKeyAlgorithm,
    String sha256Fingerprint,
    CertificateValidityStatus validityStatus,
    Long daysUntilExpiration
) {
}
