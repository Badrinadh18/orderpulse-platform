package com.orderpulse.common.exception;


public abstract class BaseDomainException extends RuntimeException {

    // Machine-readable error code (e.g., "OUT_OF_STOCK") for frontend and API clients.
    private final String errorCode;

    protected BaseDomainException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}