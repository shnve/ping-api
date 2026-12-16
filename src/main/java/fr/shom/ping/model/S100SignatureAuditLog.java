package fr.shom.ping.model;

import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// PISAC (spec-005 V11-09): registro auditable append-only de firmas S-100 Parte 15 y SECOM v1 (PUBLISH y RESIGN)
@Entity
@Table(name = "s100_signature_audit_log")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class S100SignatureAuditLog implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "batch_id", updatable = false)
    private UUID batchId;

    @Column(name = "signed_at_utc", nullable = false, updatable = false)
    private Instant signedAtUtc;

    @Column(name = "warning_id", nullable = false, updatable = false)
    private UUID warningId;

    @Column(name = "warning_full_number", length = 128, updatable = false)
    private String warningFullNumber;

    @Column(name = "language", length = 5, nullable = false, updatable = false)
    private String language;

    @Column(name = "dataset_identifier", length = 255, nullable = false, updatable = false)
    private String datasetIdentifier;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_type", length = 32, nullable = false, updatable = false)
    private SignatureOperationType operationType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false, updatable = false)
    private SignatureAuditStatus status;

    @Column(name = "gml_sha384", length = 96, updatable = false)
    private String gmlSha384;

    @Column(name = "zip_sha256", length = 64, updatable = false)
    private String zipSha256;

    @Column(name = "s100_cert_serial", length = 128, updatable = false)
    private String s100CertSerial;

    @Column(name = "s100_cert_subject", length = 512, updatable = false)
    private String s100CertSubject;

    @Column(name = "s100_cert_sha256", length = 64, updatable = false)
    private String s100CertSha256;

    @Column(name = "secom_cert_serial", length = 128, updatable = false)
    private String secomCertSerial;

    @Column(name = "secom_cert_subject", length = 512, updatable = false)
    private String secomCertSubject;

    @Column(name = "secom_cert_sha256", length = 64, updatable = false)
    private String secomCertSha256;

    @Column(name = "s100_signing_algorithm", length = 64, nullable = false, updatable = false)
    private String s100SigningAlgorithm;

    @Column(name = "secom_signing_algorithm", length = 64, nullable = false, updatable = false)
    private String secomSigningAlgorithm;

    @Column(name = "triggered_by", length = 255, nullable = false, updatable = false)
    private String triggeredBy;

    @Column(name = "error_code", length = 128, updatable = false)
    private String errorCode;

    @Column(name = "error_summary", length = 255, updatable = false)
    private String errorSummary;
}
