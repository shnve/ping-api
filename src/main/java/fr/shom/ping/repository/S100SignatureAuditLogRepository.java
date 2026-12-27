package fr.shom.ping.repository;

import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// PISAC (spec-005 V11-09): repositorio append-only y de consulta paginada para la bitacora de firmas S-100 / SECOM
public interface S100SignatureAuditLogRepository extends JpaRepository<S100SignatureAuditLog, UUID> {

    @Query(
        "SELECT l FROM S100SignatureAuditLog l "
            + "WHERE (:operationType IS NULL OR l.operationType = :operationType) "
            + "AND (:status IS NULL OR l.status = :status) "
            + "AND (:batchId IS NULL OR l.batchId = :batchId) "
            + "AND (:warningId IS NULL OR l.warningId = :warningId) "
            + "ORDER BY l.signedAtUtc DESC, l.id DESC"
    )
    Page<S100SignatureAuditLog> findFiltered(
        @Param("operationType") SignatureOperationType operationType,
        @Param("status") SignatureAuditStatus status,
        @Param("batchId") UUID batchId,
        @Param("warningId") UUID warningId,
        Pageable pageable
    );
}
