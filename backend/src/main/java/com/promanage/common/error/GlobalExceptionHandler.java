package com.promanage.common.error;

import com.promanage.common.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

    private final Clock clock;

    public GlobalExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApiException(ApiException ex, HttpServletRequest request) {
        ProblemDetail problem = buildProblem(
            ex.getStatus(),
            ex.getProblemTypeUri(),
            ex.getTitle(),
            ex.getMessage(),
            request.getRequestURI()
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(PROBLEM_JSON);
        if (ex.getRetryAfterSeconds() != null) {
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()));
        }
        return ResponseEntity.status(ex.getStatus()).headers(headers).body(problem);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> handleAuthentication(
        AuthenticationException ex,
        HttpServletRequest request
    ) {
        ProblemDetail problem = buildProblem(
            HttpStatus.UNAUTHORIZED,
            URI.create("https://promanage.dev/problems/unauthorized"),
            "Unauthorized",
            "Authentication is required or credentials are invalid.",
            request.getRequestURI()
        );
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(
        AccessDeniedException ex,
        HttpServletRequest request
    ) {
        ProblemDetail problem = buildProblem(
            HttpStatus.FORBIDDEN,
            URI.create("https://promanage.dev/problems/forbidden"),
            "Forbidden",
            "You do not have permission to perform this action.",
            request.getRequestURI()
        );
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrity(
        DataIntegrityViolationException ex,
        HttpServletRequest request
    ) {
        log.warn("Data integrity violation at {}", request.getRequestURI(), ex);
        ProblemDetail problem = buildProblem(
            HttpStatus.CONFLICT,
            URI.create("https://promanage.dev/problems/conflict"),
            "Conflict",
            "The operation conflicts with existing state.",
            request.getRequestURI()
        );
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception at {}", request.getRequestURI(), ex);
        ProblemDetail problem = buildProblem(
            HttpStatus.INTERNAL_SERVER_ERROR,
            URI.create("https://promanage.dev/problems/internal-error"),
            "Internal Server Error",
            "An unexpected error occurred.",
            request.getRequestURI()
        );
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
        MethodArgumentNotValidException ex,
        HttpHeaders headers,
        HttpStatusCode status,
        WebRequest request
    ) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        String instance = extractUri(request);
        ProblemDetail problem = buildProblem(
            HttpStatus.BAD_REQUEST,
            URI.create("https://promanage.dev/problems/validation-error"),
            "Validation Failed",
            "One or more request fields are invalid.",
            instance
        );
        problem.setProperty("errors", fieldErrors);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
        HttpMessageNotReadableException ex,
        HttpHeaders headers,
        HttpStatusCode status,
        WebRequest request
    ) {
        ProblemDetail problem = buildProblem(
            HttpStatus.BAD_REQUEST,
            URI.create("https://promanage.dev/problems/malformed-json"),
            "Malformed Request",
            "Request body could not be parsed.",
            extractUri(request)
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .contentType(PROBLEM_JSON)
            .body(problem);
    }

    private ProblemDetail buildProblem(
        HttpStatus status,
        URI type,
        String title,
        String detail,
        String instance
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        if (instance != null) {
            problem.setInstance(URI.create(instance));
        }
        problem.setProperty("correlationId", CorrelationIdFilter.currentOrGenerate());
        problem.setProperty("timestamp", Instant.now(clock).toString());
        return problem;
    }

    private String extractUri(WebRequest request) {
        if (request instanceof ServletWebRequest servletWebRequest) {
            return servletWebRequest.getRequest().getRequestURI();
        }
        return null;
    }
}
