package com.orderpulse.order_service.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ConfirmPaymentRequest(
        @NotBlank(message = "Payment transaction ID is required")
        @Size(max = 100, message = "Payment transaction ID must not exceed 100 characters")
        String paymentTransactionId
) {
    public ConfirmPaymentRequest {
        paymentTransactionId = paymentTransactionId != null ? paymentTransactionId.strip() : null;
    }
}