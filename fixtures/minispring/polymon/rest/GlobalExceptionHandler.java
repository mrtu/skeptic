package io.example.polymon.rest;

import io.example.third_party.spring.ControllerAdvice;
import io.example.third_party.spring.ExceptionHandler;

@ControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public String handleIllegalArgument(IllegalArgumentException ex) {
        return "Bad request: " + ex.getMessage();
    }

    @ExceptionHandler(RuntimeException.class)
    public String handleRuntimeException(RuntimeException ex) {
        return "Internal error: " + ex.getMessage();
    }
}
