package com.orderpulse.common.constant;


public final class HeaderConstants {


    private HeaderConstants() {}

    // Unique ID attached to every request at api-gateway to trace it across all downstream services
    public static final String CORRELATION_ID = "X-Correlation-Id";

    // Authenticated user's ID forwarded by api-gateway after JWT validation
    public static final String USER_ID = "X-User-Id";

    // Comma-separated roles (e.g., ROLE_USER, ROLE_ADMIN) forwarded by api-gateway
    public static final String USER_ROLES = "X-User-Roles";

    // Client-generated key used on POST /orders and /payments to prevent duplicate charges on retry
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
}