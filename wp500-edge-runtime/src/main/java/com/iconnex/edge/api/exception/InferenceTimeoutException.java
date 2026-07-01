package com.iconnex.edge.api.exception;

public class InferenceTimeoutException extends RuntimeException {
    public InferenceTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
