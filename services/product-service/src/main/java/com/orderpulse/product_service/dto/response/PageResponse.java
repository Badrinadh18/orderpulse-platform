package com.orderpulse.product_service.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.Objects;

/**
 * Immutable generic pagination wrapper decoupling REST responses from Spring Data's
 * internal {@code PageImpl} structure.
 *
 * <p>Serializes to a flat, predictable JSON contract ready for React pagination controls
 * (including {@code first}, {@code last}, {@code hasNext}, and {@code hasPrevious} flags)
 * without exposing internal {@code pageable} or {@code sort} metadata.
 *
 * @param <T> Element DTO type contained in {@code content} (e.g., {@link ProductResponse})
 */
@Schema(description = "Paginated response envelope containing the current page slice and navigation metadata")
public record PageResponse<T>(

        @Schema(description = "Items belonging to the current page")
        List<T> content,

        @Schema(description = "Zero-based current page index", example = "0")
        int page,

        @Schema(description = "Requested maximum number of items per page", example = "20")
        int size,

        @Schema(description = "Total number of matching items across all pages", example = "142")
        long totalElements,

        @Schema(description = "Total number of available pages", example = "8")
        int totalPages,

        @Schema(description = "True when this is the first page", example = "true")
        boolean first,

        @Schema(description = "True when this is the last page", example = "false")
        boolean last,

        @Schema(description = "True when another page exists after this one", example = "true")
        boolean hasNext,

        @Schema(description = "True when a page exists before this one", example = "false")
        boolean hasPrevious
) {
    /**
     * Compact constructor enforcing non-null, unmodifiable {@code content}.
     */
    public PageResponse {
        content = content == null ? List.of() : List.copyOf(content);
    }

    /**
     * Converts a mapped Spring Data {@link Page} (for example,
     * {@code repository.findAll(spec, pageable).map(ProductResponse::from)})
     * into an immutable {@link PageResponse}.
     */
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
}