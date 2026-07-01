package com.iconnex.edge.application.port;

/**
 * Thrown when communication with the AI ConneX Control Plane fails.
 *
 * <p>Callers must catch this and handle it gracefully — in particular,
 * inference startup must never be blocked by a registration or health
 * reporting failure (Recommendation #6).
 */
public class AiConnexClientException extends RuntimeException {

    private final int httpStatus;

    public AiConnexClientException(String message, int httpStatus) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public AiConnexClientException(String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = -1;
    }

    /** HTTP status code returned by AI ConneX, or {@code -1} for connection-level failures. */
    public int getHttpStatus() {
        return httpStatus;
    }

    public boolean isNotFound() { return httpStatus == 404; }
    public boolean isServerError() { return httpStatus >= 500; }
}
