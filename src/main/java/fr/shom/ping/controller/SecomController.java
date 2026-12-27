package fr.shom.ping.controller;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.ForbiddenException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.GetSummaryResponseObjectDto;
import fr.shom.ping.model.dto.PingResponseObjectDto;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.model.predicate.SecomSummarySearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.service.SecomService;
import fr.shom.ping.validation.NoHtml;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.grad.secom.core.models.CapabilityResponseObject;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static org.springframework.http.HttpStatus.OK;

@RestController
@RequestMapping("/secom")
@RequiredArgsConstructor
@Validated
@Tag(name = "Secom", description = "Secom API")
@Slf4j
public class SecomController {

    private static final List<String> ALLOWED_SUMMARY_PARAMS = List.of(
        "containerType", "dataProductType", "productVersion", "geometry", "unlocode", "validFrom", "validTo", "page", "pageSize"
    );

    private static final List<String> ALLOWED_OBJECT_PARAMS = List.of(
        "dataReference", "containerType", "dataProductType", "productVersion", "geometry", "unlocode", "validFrom", "validTo", "page", "pageSize"
    );

    private final PingProperties pingProperties;

    private final SecomService service;

    @GetMapping(value = "/{serviceInstanceId}/v1/ping", produces = APPLICATION_JSON)
    @Operation(summary = "Check if the service instance by serviceInstanceId is available", tags = "Secom")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(responseCode = "404", description = "Service instance {serviceInstanceId} not available", content = @Content())
    })
    @ResponseBody
    @ResponseStatus(OK)
    @Parameter(name = "serviceInstanceId", description = "ID of the service instance", example = "advertencia_local_ve_es", required = true)
    public PingResponseObjectDto checkIfServiceInstanceIsAvailable(@PathVariable @NoHtml String serviceInstanceId) {
        try {
            return service.ping(serviceInstanceId);
        } catch (NotFoundException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service instance " + serviceInstanceId + " not available", e);
        }
    }

    @GetMapping(value = "/{serviceInstanceId}/v1/capability", produces = APPLICATION_JSON)
    @Operation(summary = "Get the service instance capabilities by serviceInstanceId", tags = "Secom")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(responseCode = "404", description = "Cannot get capability for serviceInstanceId: {serviceInstanceId}", content = @Content())
    })
    @Parameter(name = "serviceInstanceId", description = "ID of the service instance", example = "advertencia_local_ve_es", required = true)
    public CapabilityResponseObject capability(@PathVariable @NoHtml String serviceInstanceId) {
        try {
            return service.getCapability(serviceInstanceId);
        } catch (NotFoundException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Cannot get capability for serviceInstanceId: " + serviceInstanceId, e);
        }
    }

    // PISAC (spec-004 V11-07/V11-08): endpoint estándar IEC 63173-2 de descubrimiento ligero de metadatos S-124
    @GetMapping(value = "/{serviceInstanceId}/v1/object/summary", produces = APPLICATION_JSON)
    @Operation(
        summary = "List S-124 navigational warning summaries from SECOM service instance",
        description = "All query parameters are optional. Returns lightweight SummaryObject metadata (UUID dataReference, "
            + "dataset identifier, localized name, size in bytes, and UTC lastModifiedDate) for in-force navigational warnings "
            + "matching optional spatial WKT (EPSG:4326, axis order: longitude latitude) and UTC temporal filters.",
        tags = "Secom"
    )
    @ApiResponses(value = {
        @ApiResponse(
            responseCode = "200",
            description = "totalItems indicates the number of in-force navigational warnings matching the filter criteria."
        ),
        @ApiResponse(responseCode = "400", description = "Incorrect request", content = @Content()),
        @ApiResponse(responseCode = "403", description = "Not authorized to access requested information", content = @Content()),
        @ApiResponse(responseCode = "404", description = "Information not found", content = @Content())
    })
    @Parameter(name = "serviceInstanceId", description = "ID of the service instance", example = "advertencia_local_ve_es", required = true)
    public GetSummaryResponseObjectDto getSummary(
        @PathVariable @NoHtml String serviceInstanceId,
        @ParameterObject @ModelAttribute("searchCriteria") @Validated SecomSummarySearchCriteria searchCriteria,
        HttpServletRequest request
    ) {
        checkParameters(searchCriteria, null, ALLOWED_SUMMARY_PARAMS, request);
        try {
            return service.getSummary(serviceInstanceId, searchCriteria);
        } catch (BadRequestException | NotFoundException | ForbiddenException e) {
            throw buildResponseStatusException("Cannot get summary object for serviceInstanceId: " + serviceInstanceId, e);
        }
    }

    @GetMapping(value = "/{serviceInstanceId}/v1/object", produces = APPLICATION_JSON)
    @Operation(
        summary = "Obtain S-124 navigation warning data from service instance",
        description = "All query parameters are optional. This service instance offers data with containerType=1 and dataProductType=S124. "
            + "Leave dataReference empty to retrieve all published navigational warnings in the series. If used, dataReference is the UUID "
            + "of a navigational warning (e.g. 45c70257-318a-49e6-b789-3218e1316b59 in "
            + "https://pisac.shn.gob.ve/avurnav-notice/45c70257-318a-49e6-b789-3218e1316b59).",
        tags = "Secom"
    )
    @ApiResponses(value = {
        @ApiResponse(
            responseCode = "200",
            description = "totalItems indicates the number of navigational warnings in force matching the filter criteria. "
                + "A responseText is used when navigational warning data is missing in the response."
        ),
        @ApiResponse(responseCode = "400", description = "Incorrect request", content = @Content()),
        @ApiResponse(responseCode = "404", description = "Information not found", content = @Content()),
        @ApiResponse(responseCode = "403", description = "Not authorized to access requested information", content = @Content())
    })
    @Parameter(name = "serviceInstanceId", description = "ID of the service instance", example = "advertencia_local_ve_es", required = true)
    public GetResponseObjectDto getResponseObject(
        @PathVariable @NoHtml String serviceInstanceId,
        @ParameterObject @ModelAttribute("searchCriteria") @Validated SecomGetResponseObjectSearchCriteria searchCriteria,
        HttpServletRequest request
    ) {
        checkParameters(searchCriteria, searchCriteria.getDataReference(), ALLOWED_OBJECT_PARAMS, request);
        try {
            return service.getResponseObject(serviceInstanceId, searchCriteria);
        } catch (BadRequestException | NotFoundException | ForbiddenException e) {
            throw buildResponseStatusException("Cannot get response object for serviceInstanceId: " + serviceInstanceId, e);
        }
    }

    public static ResponseStatusException buildResponseStatusException(String preambleErrorMessage, Exception e) {
        final String message = String.format("%s. Error: %s", preambleErrorMessage, e.getMessage());
        final HttpStatus status = switch (e.getClass().getSimpleName()) {
            case "BadRequestException" -> HttpStatus.BAD_REQUEST;
            case "NotFoundException" -> HttpStatus.NOT_FOUND;
            case "ForbiddenException" -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };

        log.warn(message);
        return new ResponseStatusException(status, message, e);
    }

    // PISAC (spec-004 D-4): respuestas de error 400/403/404 en application/json conforme a IEC 63173-2 / SECOMLib
    @ExceptionHandler({
        ResponseStatusException.class,
        MethodArgumentNotValidException.class,
        BindException.class,
        MethodArgumentTypeMismatchException.class,
        ConstraintViolationException.class
    })
    public ResponseEntity<Object> handleSecomExceptions(Exception ex, HttpServletRequest request) {
        final HttpStatus status;
        final String safeMessage;

        if (ex instanceof ResponseStatusException rse) {
            status = HttpStatus.valueOf(rse.getStatusCode().value());
            safeMessage = status.is5xxServerError()
                ? "Internal Server Error"
                : (rse.getReason() != null ? rse.getReason() : status.getReasonPhrase());
        } else if (ex instanceof BindException bindEx) {
            status = HttpStatus.BAD_REQUEST;
            final FieldError fieldError = bindEx.getFieldError();
            safeMessage = fieldError != null
                ? "Wrong parameter value: " + fieldError.getField() + "."
                : "Bad Request";
        } else if (ex instanceof MethodArgumentTypeMismatchException mismatchEx) {
            status = HttpStatus.BAD_REQUEST;
            safeMessage = "Wrong parameter value: " + mismatchEx.getName() + ".";
        } else if (ex instanceof ConstraintViolationException) {
            status = HttpStatus.BAD_REQUEST;
            safeMessage = "Wrong parameter value: invalid characters in request parameter.";
        } else {
            status = HttpStatus.BAD_REQUEST;
            safeMessage = "Bad Request";
        }

        final String uri = request != null && request.getRequestURI() != null ? request.getRequestURI() : "";
        final Object body;
        if (uri.endsWith("/v1/object/summary")) {
            final GetSummaryResponseObjectDto summaryError = new GetSummaryResponseObjectDto();
            summaryError.setResponseText(safeMessage);
            body = summaryError;
        } else if (uri.endsWith("/v1/object")) {
            final GetResponseObjectDto objectError = new GetResponseObjectDto();
            objectError.setResponseText(safeMessage);
            body = objectError;
        } else if (uri.endsWith("/v1/ping")) {
            body = new PingResponseObjectDto();
        } else {
            body = Map.of();
        }

        return ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_JSON)
            .body(body);
    }

    private void checkParameters(
        SecomSummarySearchCriteria searchCriteria,
        UUID dataReference,
        List<String> allowedParams,
        HttpServletRequest request
    ) {
        checkAllowedAndSingleValuedParams(allowedParams, request);
        try {
            SecomService.validateSearchCriteria(searchCriteria, dataReference, pingProperties);
        } catch (BadRequestException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    private static void checkAllowedAndSingleValuedParams(List<String> allowedParams, HttpServletRequest request) {
        if (request == null || request.getParameterMap() == null) {
            return;
        }
        final Map<String, String[]> requestParams = request.getParameterMap();
        for (Map.Entry<String, String[]> entry : requestParams.entrySet()) {
            final String param = entry.getKey();
            if (!allowedParams.contains(param)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid parameter: " + param);
            }
            if (entry.getValue() != null && entry.getValue().length > 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate parameter: " + param);
            }
        }
    }
}
