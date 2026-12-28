package com.orderpulse.user_service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when attempting to create or update a resource with a unique value
 * (such as email, username, or phone number) that already exists in the database.
 *
 * <p>Annotated with {@link HttpStatus#CONFLICT} (409) so Spring returns the
 * proper REST status code even when no custom handler intercepts it.
 */
@ResponseStatus(HttpStatus.CONFLICT)
public class DuplicateResourceException extends RuntimeException {

    public DuplicateResourceException(String message) {
        super(message);
    }
}