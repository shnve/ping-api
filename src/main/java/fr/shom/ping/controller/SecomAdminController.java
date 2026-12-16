package fr.shom.ping.controller;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.SecomKeystoreUnavailableException;
import fr.shom.ping.exception.SecomResignConflictException;
import fr.shom.ping.model.dto.AdminErrorResponseDto;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.dto.S100SignatureAuditEntryDto;
import fr.shom.ping.model.dto.SecomCertificatesStatusDto;
import fr.shom.ping.model.dto.SecomResignResultDto;
import fr.shom.ping.model.enums.SignatureAuditStatus;
import fr.shom.ping.model.enums.SignatureOperationType;
import fr.shom.ping.service.S100SignatureAuditService;
import fr.shom.ping.service.SecomService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.security.Principal;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

// PISAC (spec-005 V11-09): controlador administrativo de gobernanza criptografica OHI S-100 / SECOM exclusivo para functional-admin
@Hidden
@RestController
@RequestMapping("/admin-api/secom")
@RequiredArgsConstructor
@Tag(name = "SECOM Governance (Admin)", description = "OHI S-100 / SECOM Cryptographic Governance Admin API")
public class SecomAdminController {

    private final SecomService secomService;
    private final S100SignatureAuditService s100SignatureAuditService;

    @GetMapping(value = "/certificates-status", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get public X.509 status of active S-100 and SECOM signing certificates")
    @PreAuthorize("hasAuthority('functional-admin')")
    public SecomCertificatesStatusDto getCertificatesStatus() {
        return secomService.getCertificatesStatus();
    }

    @PostMapping(value = "/resign-published", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Atomically regenerate and re-sign all published in-force S-124 navigational warning packages")
    @PreAuthorize("hasAuthority('functional-admin')")
    public SecomResignResultDto resignPublished(@Parameter(hidden = true) Principal principal) {
        final String actor = principal != null ? principal.getName() : null;
        return secomService.resignAllPublishedWarnings(actor);
    }

    @GetMapping(value = "/signature-audit", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Search S-100 / SECOM digital signature audit log")
    @PreAuthorize("hasAuthority('functional-admin')")
    public PageResponseDto<S100SignatureAuditEntryDto> getSignatureAudit(
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @RequestParam(required = false) SignatureOperationType operationType,
        @RequestParam(required = false) SignatureAuditStatus status,
        @RequestParam(required = false) UUID batchId,
        @RequestParam(required = false) UUID warningId
    ) {
        return s100SignatureAuditService.searchAuditLog(operationType, status, batchId, warningId, page, size);
    }

    @ExceptionHandler(SecomResignConflictException.class)
    public ResponseEntity<AdminErrorResponseDto> handleResignConflict(SecomResignConflictException ex) {
        final String code = StringUtils.defaultIfBlank(ex.getCode(), SecomResignConflictException.ERROR_CODE);
        return buildErrorResponse(HttpStatus.CONFLICT, code);
    }

    @ExceptionHandler(SecomKeystoreUnavailableException.class)
    public ResponseEntity<AdminErrorResponseDto> handleKeystoreUnavailable(SecomKeystoreUnavailableException ex) {
        final String code = StringUtils.defaultIfBlank(
            ex.getCode(),
            SecomKeystoreUnavailableException.CODE_UNAVAILABLE
        );
        return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, code);
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<AdminErrorResponseDto> handleBadRequest(BadRequestException ex) {
        final String code = StringUtils.defaultIfBlank(ex.getMessage(), S100SignatureAuditService.INVALID_FILTER_CODE);
        return buildErrorResponse(HttpStatus.BAD_REQUEST, code);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<AdminErrorResponseDto> handleTypeMismatch(MethodArgumentTypeMismatchException ignored) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, S100SignatureAuditService.INVALID_FILTER_CODE);
    }

    private static ResponseEntity<AdminErrorResponseDto> buildErrorResponse(HttpStatus status, String code) {
        return ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_JSON)
            .body(new AdminErrorResponseDto(Instant.now(), status.value(), code, code));
    }
}
