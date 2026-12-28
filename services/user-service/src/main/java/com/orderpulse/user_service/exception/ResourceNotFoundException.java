package com.orderpulse.user_service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a requested entity cannot be found in the database
 * (for example, looking up a user by ID, email, or username).
 *
 * <p>Annotated with {@link HttpStatus#NOT_FOUND} (404) so Spring returns the
 * proper REST status code even when no custom handler intercepts it.
 */
@ResponseStatus(HttpStatus.NOT_FOUND)
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}