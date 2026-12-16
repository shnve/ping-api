package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.model.S100SignatureAuditLog;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.dto.S100SignatureAuditEntryDto;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.repository.S100SignatureAuditLogRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// PISAC (spec-005 V11-09): servicio de persistencia append-only y consulta paginada de la bitacora de firmas OHI S-100 / SECOM
@Slf4j
@Service
@RequiredArgsConstructor
public class S100SignatureAuditService {

    public static final int MAX_AUDIT_PAGE_SIZE = 100;
    public static final String INVALID_FILTER_CODE = "secom.audit.invalid-filter";

    private final S100SignatureAuditLogRepository repository;

    /**
     * En el flujo PUBLISH exitoso participa en la misma transaccion de {@code WarningAdminService.approve}:
     * si la publicacion del aviso hiciera rollback en un paso posterior, el asiento SUCCESS tambien se revierte
     * y nunca quedan registros SUCCESS huerfanos.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public S100SignatureAuditLog recordPublishSuccess(S100SignatureAuditLog entry) {
        ensureId(entry);
        return repository.save(entry);
    }

    /**
     * Si la firma inicial falla durante PUBLISH (provocando rollback de la publicacion), se registra la evidencia
     * FAILED en una transaccion corta independiente para auditoria y diagnostico.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public S100SignatureAuditLog recordPublishFailure(S100SignatureAuditLog entry) {
        ensureId(entry);
        return repository.save(entry);
    }

    /**
     * En el lote RESIGN (ejecutado fuera de transaccion global para no chocar con statement_timeout=30000),
     * cada paquete firmado o fallido se persiste de inmediato en una transaccion corta independiente.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public S100SignatureAuditLog recordResignEntry(S100SignatureAuditLog entry) {
        ensureId(entry);
        return repository.save(entry);
    }

    @Transactional(readOnly = true)
    public PageResponseDto<S100SignatureAuditEntryDto> searchAuditLog(
        SignatureOperationType operationType,
        SignatureAuditStatus status,
        UUID batchId,
        UUID warningId,
        int page,
        int size
    ) {
        if (page < 0 || size < 1 || size > MAX_AUDIT_PAGE_SIZE) {
            throw new BadRequestException(INVALID_FILTER_CODE);
        }
        final Page<S100SignatureAuditEntryDto> mappedPage = repository.findFiltered(
            operationType,
            status,
            batchId,
            warningId,
            PageRequest.of(page, size)
        ).map(S100SignatureAuditEntryDto::fromEntity);
        return PageResponseDto.from(mappedPage);
    }

    private static void ensureId(S100SignatureAuditLog entry) {
        if (entry.getId() == null) {
            entry.setId(UUID.randomUUID());
        }
    }
}
