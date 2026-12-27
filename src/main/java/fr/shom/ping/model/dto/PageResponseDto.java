package fr.shom.ping.model.dto;

import java.util.List;
import org.springframework.data.domain.Page;

// PISAC (spec-005 §3.2.C): contenedor paginado estable que evita serializar PageImpl crudo de Spring Data 3.4
public record PageResponseDto<T>(
    List<T> content,
    int totalPages,
    long totalElements,
    int number,
    int size,
    PageableSummaryDto pageable,
    boolean first,
    boolean last
) {

    public static <T> PageResponseDto<T> from(Page<T> springPage) {
        return new PageResponseDto<>(
            springPage.getContent(),
            springPage.getTotalPages(),
            springPage.getTotalElements(),
            springPage.getNumber(),
            springPage.getSize(),
            new PageableSummaryDto(springPage.getNumber(), springPage.getSize()),
            springPage.isFirst(),
            springPage.isLast()
        );
    }
}
