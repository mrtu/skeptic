package io.example.polymon.rest;

import io.example.third_party.spring.RestControllerAdvice;
import io.example.third_party.spring.ExceptionHandler;

/**
 * REST-specific exception handler.
 * Example of @RestControllerAdvice (returns JSON instead of views).
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(IllegalStateException.class)
    public ErrorResponse handleIllegalState(IllegalStateException ex) {
        return new ErrorResponse("INVALID_STATE", ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ErrorResponse handleGeneric(Exception ex) {
        return new ErrorResponse("INTERNAL_ERROR", "An unexpected error occurred");
    }

    static class ErrorResponse {
        public final String code;
        public final String message;

        ErrorResponse(String code, String message) {
            this.code = code;
            this.message = message;
        }
    }
}
