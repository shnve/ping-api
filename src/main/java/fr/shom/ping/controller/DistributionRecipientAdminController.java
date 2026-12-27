package fr.shom.ping.controller;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.DuplicateDistributionRecipientException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.dto.AdminErrorResponseDto;
import fr.shom.ping.model.dto.DistributionRecipientActivePatchDto;
import fr.shom.ping.model.dto.DistributionRecipientDto;
import fr.shom.ping.model.dto.DistributionRecipientUpsertDto;
import fr.shom.ping.model.dto.DistributionSerieOptionDto;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.service.DistributionRecipientAdminService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

// PISAC (spec-009 §4.2): controlador administrativo de destinatarios de distribucion automatica exclusivo para functional-admin
@Hidden
@RestController
@RequestMapping("/admin-api/distribution-recipients")
@RequiredArgsConstructor
@Tag(name = "Distribution Recipients (Admin)", description = "Automated Email Distribution Recipients Admin API")
public class DistributionRecipientAdminController {

    private final DistributionRecipientAdminService service;

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Search automated email distribution recipients")
    @PreAuthorize("hasAuthority('functional-admin')")
    public PageResponseDto<DistributionRecipientDto> search(
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @RequestParam(required = false) String search,
        @RequestParam(required = false) Boolean active,
        @RequestParam(required = false) DistributionDeliveryFormat deliveryFormat
    ) {
        return service.search(search, active, deliveryFormat, page, size);
    }

    @GetMapping(value = "/eligible-series", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "List all series with their canonical English S-124 generation capability flag")
    @PreAuthorize("hasAuthority('functional-admin')")
    public List<DistributionSerieOptionDto> listEligibleSeries() {
        return service.listEligibleSeriesOptions();
    }

    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get a distribution recipient by ID")
    @PreAuthorize("hasAuthority('functional-admin')")
    public DistributionRecipientDto findById(@PathVariable UUID id) {
        return service.findById(id);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a new automated email distribution recipient")
    @PreAuthorize("hasAuthority('functional-admin')")
    public DistributionRecipientDto create(
        @Valid @RequestBody DistributionRecipientUpsertDto dto,
        @Parameter(hidden = true) Principal principal
    ) {
        return service.create(dto, principal != null ? principal.getName() : null);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Update an existing automated email distribution recipient")
    @PreAuthorize("hasAuthority('functional-admin')")
    public DistributionRecipientDto update(
        @PathVariable UUID id,
        @Valid @RequestBody DistributionRecipientUpsertDto dto,
        @Parameter(hidden = true) Principal principal
    ) {
        return service.update(id, dto, principal != null ? principal.getName() : null);
    }

    @PatchMapping(
        value = "/{id}/active",
        consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE
    )
    @Operation(summary = "Activate or deactivate a distribution recipient")
    @PreAuthorize("hasAuthority('functional-admin')")
    public DistributionRecipientDto updateActive(
        @PathVariable UUID id,
        @Valid @RequestBody DistributionRecipientActivePatchDto dto,
        @Parameter(hidden = true) Principal principal
    ) {
        return service.updateActive(id, Boolean.TRUE.equals(dto.getActive()), principal != null ? principal.getName() : null);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a distribution recipient")
    @PreAuthorize("hasAuthority('functional-admin')")
    public void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    @ExceptionHandler(DuplicateDistributionRecipientException.class)
    public ResponseEntity<AdminErrorResponseDto> handleDuplicateEmail(DuplicateDistributionRecipientException ex) {
        final String code = StringUtils.defaultIfBlank(ex.getCode(), DuplicateDistributionRecipientException.ERROR_CODE);
        return buildErrorResponse(HttpStatus.CONFLICT, code);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<AdminErrorResponseDto> handleConcurrentEmailCollision(DataIntegrityViolationException ignored) {
        return buildErrorResponse(HttpStatus.CONFLICT, DuplicateDistributionRecipientException.ERROR_CODE);
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<AdminErrorResponseDto> handleNotFound(NotFoundException ex) {
        final String code = StringUtils.defaultIfBlank(
            ex.getMessage(),
            DistributionRecipientAdminService.CODE_RECIPIENT_NOT_FOUND
        );
        return buildErrorResponse(HttpStatus.NOT_FOUND, code);
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<AdminErrorResponseDto> handleBadRequest(BadRequestException ex) {
        final String code = StringUtils.defaultIfBlank(
            ex.getMessage(),
            DistributionRecipientAdminService.CODE_INVALID_FILTER
        );
        return buildErrorResponse(HttpStatus.BAD_REQUEST, code);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<AdminErrorResponseDto> handleValidation(MethodArgumentNotValidException ex) {
        final FieldError firstError = ex.getBindingResult().getFieldError();
        final String code = firstError != null && StringUtils.isNotBlank(firstError.getDefaultMessage())
            ? firstError.getDefaultMessage()
            : DistributionRecipientAdminService.CODE_INVALID_FILTER;
        return buildErrorResponse(HttpStatus.BAD_REQUEST, code);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<AdminErrorResponseDto> handleTypeMismatch(MethodArgumentTypeMismatchException ignored) {
        return buildErrorResponse(HttpStatus.BAD_REQUEST, DistributionRecipientAdminService.CODE_INVALID_FILTER);
    }

    private static ResponseEntity<AdminErrorResponseDto> buildErrorResponse(HttpStatus status, String code) {
        return ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_JSON)
            .body(new AdminErrorResponseDto(Instant.now(), status.value(), code, code));
    }
}
