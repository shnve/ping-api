package fr.shom.ping.model.dto;

// PISAC (spec-005 §3.2.C): resumen de paginacion compatible con Page<T> y <app-ping-paginator> en ping-web
public record PageableSummaryDto(
    int pageNumber,
    int pageSize
) {
}
