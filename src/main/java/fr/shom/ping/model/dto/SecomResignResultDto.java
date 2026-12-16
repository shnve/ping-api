package fr.shom.ping.model.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// PISAC (spec-005 §3.2.B): resumen auditable devuelto al completar POST /admin-api/secom/resign-published
public record SecomResignResultDto(
    UUID batchId,
    Instant startedAtUtc,
    Instant completedAtUtc,
    long durationMs,
    String triggeredBy,
    boolean embeddedTestKeystore,
    int totalPublishedEvaluated,
    int eligibleWarningsCount,
    int skippedNonS124WarningsCount,
    int packagesResignedSuccess,
    int packagesFailedCount,
    String s100CertificateSerial,
    String s100CertificateSubject,
    String s100CertificateSha256,
    String secomCertificateSerial,
    String secomCertificateSubject,
    String secomCertificateSha256,
    List<ResignFailureItemDto> failures
) {
}
