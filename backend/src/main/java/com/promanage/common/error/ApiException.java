package com.promanage.common.error;

import java.net.URI;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String problemType;
    private final String title;
    private final Long retryAfterSeconds;

    public ApiException(HttpStatus status, String problemType, String title, String detail) {
        this(status, problemType, title, detail, null);
    }

    public ApiException(
        HttpStatus status,
        String problemType,
        String title,
        String detail,
        Long retryAfterSeconds
    ) {
        super(detail);
        this.status = status;
        this.problemType = problemType;
        this.title = title;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public URI getProblemTypeUri() {
        return URI.create("https://promanage.dev/problems/" + problemType);
    }

    public String getTitle() {
        return title;
    }

    public Long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static ApiException badRequest(String problemType, String title, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, problemType, title, detail);
    }

    public static ApiException unauthorized(String problemType, String title, String detail) {
        return new ApiException(HttpStatus.UNAUTHORIZED, problemType, title, detail);
    }

    public static ApiException forbidden(String problemType, String title, String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, problemType, title, detail);
    }

    public static ApiException notFound(String problemType, String title, String detail) {
        return new ApiException(HttpStatus.NOT_FOUND, problemType, title, detail);
    }

    public static ApiException conflict(String problemType, String title, String detail) {
        return new ApiException(HttpStatus.CONFLICT, problemType, title, detail);
    }

    public static ApiException tooManyRequests(String detail, long retryAfterSeconds) {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "rate-limit-exceeded",
            "Too Many Requests",
            detail,
            retryAfterSeconds
        );
    }
}
