package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.error.ApiException;
import com.promanage.common.web.ClientIpResolver;
import com.promanage.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public GitHub webhook endpoint.
 *
 * <p>Check order: rate limit, bounded body read (413), content type (415), connection lookup,
 * HMAC-SHA256 over the raw body before parsing (uniform 401), header and JSON validation (400),
 * then the atomic delivery + outbox write (202).
 */
@RestController
@RequestMapping("/api/v1/github/webhooks")
public class GithubWebhookController {

    private static final Logger log = LoggerFactory.getLogger(GithubWebhookController.class);
    private static final int MAX_HEADER_LENGTH = 100;
    private static final int MAX_REPO_FULL_NAME_LENGTH = 200;
    private static final int MAX_ACTOR_LOGIN_LENGTH = 100;

    private final GithubWebhookRateLimiter rateLimiter;
    private final GithubWebhookBodyReader bodyReader;
    private final GithubConnectionService connectionService;
    private final GithubSecretCipher secretCipher;
    private final GithubWebhookSignature signature;
    private final GithubIngestService ingestService;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    public GithubWebhookController(
        GithubWebhookRateLimiter rateLimiter,
        GithubWebhookBodyReader bodyReader,
        GithubConnectionService connectionService,
        GithubSecretCipher secretCipher,
        GithubWebhookSignature signature,
        GithubIngestService ingestService,
        ObjectMapper objectMapper,
        AppProperties properties
    ) {
        this.rateLimiter = rateLimiter;
        this.bodyReader = bodyReader;
        this.connectionService = connectionService;
        this.secretCipher = secretCipher;
        this.signature = signature;
        this.ingestService = ingestService;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @PostMapping("/{connectionId}")
    public ResponseEntity<Map<String, Object>> receive(
        @PathVariable String connectionId,
        HttpServletRequest httpRequest
    ) {
        rateLimiter.check(connectionId, ClientIpResolver.resolve(httpRequest));

        byte[] rawBody = bodyReader.read(
            httpRequest,
            properties.getGithub().getWebhook().getMaxPayloadBytes()
        );
        requireJsonContentType(httpRequest);

        GithubConnectionEntity connection = connectionService.requireActiveForWebhook(connectionId);
        String secret;
        try {
            secret = secretCipher.decrypt(
                connection.getId(),
                connection.getSecretCiphertext(),
                connection.getSecretKeyVersion()
            );
        } catch (IllegalStateException ex) {
            boolean newlyFlagged = connectionService.markSecretUnreadable(connection.getId());
            if (newlyFlagged) {
                log.error(
                    "GitHub connection {} secret is unreadable with the configured APP_GITHUB_SECRET_ENCRYPTION_KEY; "
                        + "PM must rotate the connection secret.",
                    connection.getId()
                );
            }
            throw GithubWebhookRejections.unauthorized();
        }
        if (!signature.isValid(secret, rawBody, httpRequest.getHeader("X-Hub-Signature-256"))) {
            throw GithubWebhookRejections.unauthorized();
        }

        String deliveryId = requireHeader(httpRequest, "X-GitHub-Delivery");
        String eventType = requireHeader(httpRequest, "X-GitHub-Event");
        if (deliveryId.length() > MAX_HEADER_LENGTH || eventType.length() > MAX_HEADER_LENGTH) {
            throw ApiException.badRequest(
                "invalid-webhook-header",
                "Bad Request",
                "X-GitHub-Delivery or X-GitHub-Event is too long."
            );
        }

        WebhookPayload payload = parsePayload(rawBody);
        ingestService.ingest(
            connection.getProjectId(),
            connection.getId(),
            deliveryId,
            eventType,
            payload.repositoryId(),
            payload.repositoryFullName(),
            payload.actorLogin(),
            rawBody
        );

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "accepted"));
    }

    private void requireJsonContentType(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (!StringUtils.hasText(contentType)) {
            throw ApiException.unsupportedMediaType("Content-Type must be application/json.");
        }
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(contentType);
        } catch (Exception ex) {
            throw ApiException.unsupportedMediaType("Content-Type must be application/json.");
        }
        if (!MediaType.APPLICATION_JSON.isCompatibleWith(mediaType)) {
            throw ApiException.unsupportedMediaType("Content-Type must be application/json.");
        }
    }

    private static String requireHeader(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        if (!StringUtils.hasText(value)) {
            throw ApiException.badRequest(
                "missing-webhook-header",
                "Bad Request",
                "Required header " + name + " is missing."
            );
        }
        return value.trim();
    }

    private WebhookPayload parsePayload(byte[] rawBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (IOException ex) {
            throw ApiException.badRequest(
                "malformed-webhook-payload",
                "Bad Request",
                "Webhook payload is not valid JSON."
            );
        }
        JsonNode repository = root.path("repository");
        Long repositoryId = repository.hasNonNull("id") ? repository.get("id").asLong() : null;
        String fullName = repository.hasNonNull("full_name")
            ? truncate(repository.get("full_name").asText(), MAX_REPO_FULL_NAME_LENGTH)
            : null;
        String actorLogin = root.path("sender").hasNonNull("login")
            ? truncate(root.path("sender").get("login").asText(), MAX_ACTOR_LOGIN_LENGTH)
            : null;
        return new WebhookPayload(repositoryId, fullName, actorLogin);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record WebhookPayload(Long repositoryId, String repositoryFullName, String actorLogin) {}
}
