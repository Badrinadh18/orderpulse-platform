package com.orderpulse.order_service.dto.response;

import org.springframework.data.domain.Page;

import java.util.List;
import java.util.Objects;
/**
 * Immutable pagination envelope decoupling REST responses from Spring Data's
 * {@code PageImpl}, matching {@code product-service}'s exact JSON contract.
 */
public record PageResponse<T>(
        List<T> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last,
        boolean hasNext,
        boolean hasPrevious
) {
    public PageResponse {
        content = content == null ? List.of() : List.copyOf(content);
    }

    public static <T> PageResponse<T> from(Page<T> page) {
        Objects.requireNonNull(page, "Page must not be null");
        return new PageResponse<>(
                page.getContent(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isFirst(),
                page.isLast(),
                page.hasNext(),
                page.hasPrevious()
        );
    }

    public static <T> PageResponse<T> ofContent(List<T> content, Page<?> metadata) {
        Objects.requireNonNull(metadata, "Page metadata must not be null");
        return new PageResponse<>(
                content,
                metadata.getNumber(),
                metadata.getSize(),
                metadata.getTotalElements(),
                metadata.getTotalPages(),
                metadata.isFirst(),
                metadata.isLast(),
                metadata.hasNext(),
                metadata.hasPrevious()
        );
    }
}