package io.p2pchat.common;

import org.springframework.http.HttpStatus;

/** An error whose message is safe to return to the caller verbatim. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
