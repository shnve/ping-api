package fr.shom.ping.model.dto;

import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import java.time.Instant;
import java.util.UUID;

// PISAC (spec-005 §3.2.C): fila proyectada de solo lectura para GET /admin-api/secom/signature-audit
public record S100SignatureAuditEntryDto(
    UUID id,
    UUID batchId,
    Instant signedAtUtc,
    UUID warningId,
    String warningFullNumber,
    String language,
    String datasetIdentifier,
    SignatureOperationType operationType,
    SignatureAuditStatus status,
    String gmlSha384,
    String zipSha256,
    String s100CertSerial,
    String s100CertSubject,
    String s100CertSha256,
    String secomCertSerial,
    String secomCertSubject,
    String secomCertSha256,
    String s100SigningAlgorithm,
    String secomSigningAlgorithm,
    String triggeredBy,
    String errorCode,
    String errorSummary
) {

    public static S100SignatureAuditEntryDto fromEntity(S100SignatureAuditLog entity) {
        return new S100SignatureAuditEntryDto(
            entity.getId(),
            entity.getBatchId(),
            entity.getSignedAtUtc(),
            entity.getWarningId(),
            entity.getWarningFullNumber(),
            entity.getLanguage(),
            entity.getDatasetIdentifier(),
            entity.getOperationType(),
            entity.getStatus(),
            entity.getGmlSha384(),
            entity.getZipSha256(),
            entity.getS100CertSerial(),
            entity.getS100CertSubject(),
            entity.getS100CertSha256(),
            entity.getSecomCertSerial(),
            entity.getSecomCertSubject(),
            entity.getSecomCertSha256(),
            entity.getS100SigningAlgorithm(),
            entity.getSecomSigningAlgorithm(),
            entity.getTriggeredBy(),
            entity.getErrorCode(),
            entity.getErrorSummary()
        );
    }
}
