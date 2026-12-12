package com.promanage.github;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.github.GithubConnectionDtos.ConnectionResponse;
import com.promanage.github.GithubConnectionDtos.CreateConnectionRequest;
import com.promanage.github.GithubConnectionDtos.CreateRepositoryRequest;
import com.promanage.github.GithubConnectionDtos.RepositoryResponse;
import com.promanage.github.GithubConnectionDtos.RotateSecretResponse;
import com.promanage.github.GithubConnectionDtos.UpdateConnectionRequest;
import com.promanage.github.GithubSecretCipher.EncryptedSecret;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class GithubConnectionService {

    public record CreatedConnection(ConnectionResponse connection, String secret) {}

    private static final int SECRET_BYTES = 32;
    private static final Pattern REPOSITORY_FULL_NAME =
        Pattern.compile("^[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}$");

    private final GithubConnectionRepository connectionRepository;
    private final GithubRepositoryJpaRepository repositoryRepository;
    private final GithubDeliveryRepository deliveryRepository;
    private final ProjectRepository projectRepository;
    private final GithubSecretCipher secretCipher;
    private final AuditService auditService;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public GithubConnectionService(
        GithubConnectionRepository connectionRepository,
        GithubRepositoryJpaRepository repositoryRepository,
        GithubDeliveryRepository deliveryRepository,
        ProjectRepository projectRepository,
        GithubSecretCipher secretCipher,
        AuditService auditService,
        Clock clock
    ) {
        this.connectionRepository = connectionRepository;
        this.repositoryRepository = repositoryRepository;
        this.deliveryRepository = deliveryRepository;
        this.projectRepository = projectRepository;
        this.secretCipher = secretCipher;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public CreatedConnection createConnection(
        AuthenticatedUser actor,
        CreateConnectionRequest req,
        String clientIp
    ) {
        ProjectEntity project = requireProject();
        String name = req.name().trim();
        if (connectionRepository.existsByProjectIdAndNameIgnoreCase(project.getId(), name)) {
            throw ApiException.conflict(
                "github-connection-name-conflict",
                "Conflict",
                "A GitHub connection with this name already exists."
            );
        }

        Instant now = Instant.now(clock);
        UUID connectionId = UUID.randomUUID();
        String secret = generateSecret();
        EncryptedSecret encrypted = secretCipher.encrypt(connectionId, secret);

        GithubConnectionEntity connection = new GithubConnectionEntity();
        connection.setId(connectionId);
        connection.setProjectId(project.getId());
        connection.setName(name);
        connection.setStatus(GithubConnectionStatus.ACTIVE);
        connection.setSecretCiphertext(encrypted.ciphertext());
        connection.setSecretKeyVersion(encrypted.keyVersion());
        connection.setSecretUnreadable(false);
        connection.setSecretCreatedAt(now);
        connection.setNotifyUnassignedRepoEvents(Boolean.TRUE.equals(req.notifyUnassignedRepoEvents()));
        connection.setCreatedByUserId(actor.userId());
        connection.setCreatedAt(now);
        connection.setUpdatedAt(now);
        connectionRepository.saveAndFlush(connection);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_CONNECTION_CREATED",
            "GITHUB_CONNECTION",
            connectionId.toString(),
            clientIp,
            Map.of("name", name, "notifyUnassignedRepoEvents", connection.isNotifyUnassignedRepoEvents())
        );

        return new CreatedConnection(toResponse(connection), secret);
    }

    @Transactional(readOnly = true)
    public List<ConnectionResponse> listConnections(AuthenticatedUser actor) {
        ProjectEntity project = requireProject();
        return connectionRepository.findAllByProjectIdOrderByNameAsc(project.getId()).stream()
            .map(this::toResponse)
            .toList();
    }

    @Transactional
    public ConnectionResponse updateConnection(
        AuthenticatedUser actor,
        UUID connectionId,
        UpdateConnectionRequest req,
        String clientIp
    ) {
        ProjectEntity project = requireProject();
        GithubConnectionEntity connection = requireConnection(project.getId(), connectionId);
        if (req.name() == null && req.status() == null && req.notifyUnassignedRepoEvents() == null) {
            throw ApiException.badRequest(
                "empty-update",
                "Bad Request",
                "Specify at least one of name, status or notifyUnassignedRepoEvents."
            );
        }

        Map<String, Object> changes = new LinkedHashMap<>();
        if (req.name() != null) {
            String name = req.name().trim();
            if (!StringUtils.hasText(name)) {
                throw ApiException.badRequest(
                    "invalid-connection-name",
                    "Bad Request",
                    "Connection name cannot be blank."
                );
            }
            if (!name.equalsIgnoreCase(connection.getName())
                && connectionRepository.existsByProjectIdAndNameIgnoreCase(project.getId(), name)) {
                throw ApiException.conflict(
                    "github-connection-name-conflict",
                    "Conflict",
                    "A GitHub connection with this name already exists."
                );
            }
            connection.setName(name);
            changes.put("name", name);
        }
        if (req.status() != null) {
            connection.setStatus(req.status());
            changes.put("status", req.status().name());
        }
        if (req.notifyUnassignedRepoEvents() != null) {
            connection.setNotifyUnassignedRepoEvents(req.notifyUnassignedRepoEvents());
            changes.put("notifyUnassignedRepoEvents", req.notifyUnassignedRepoEvents());
        }
        connection.setUpdatedAt(Instant.now(clock));
        connectionRepository.saveAndFlush(connection);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_CONNECTION_UPDATED",
            "GITHUB_CONNECTION",
            connectionId.toString(),
            clientIp,
            changes
        );
        return toResponse(connection);
    }

    @Transactional
    public void deleteConnection(AuthenticatedUser actor, UUID connectionId, String clientIp) {
        ProjectEntity project = requireProject();
        GithubConnectionEntity connection = requireConnection(project.getId(), connectionId);
        if (repositoryRepository.countByConnectionId(connectionId) > 0) {
            throw ApiException.conflict(
                "github-connection-has-repositories",
                "Conflict",
                "Remove the registered repositories before deleting this connection."
            );
        }
        if (deliveryRepository.countByConnectionId(connectionId) > 0) {
            throw ApiException.conflict(
                "github-connection-has-deliveries",
                "Conflict",
                "This connection has stored deliveries. Disable it instead of deleting it."
            );
        }
        connectionRepository.delete(connection);
        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_CONNECTION_DELETED",
            "GITHUB_CONNECTION",
            connectionId.toString(),
            clientIp,
            Map.of("name", connection.getName())
        );
    }

    @Transactional
    public RotateSecretResponse rotateSecret(AuthenticatedUser actor, UUID connectionId, String clientIp) {
        ProjectEntity project = requireProject();
        GithubConnectionEntity connection = requireConnection(project.getId(), connectionId);

        String secret = generateSecret();
        EncryptedSecret encrypted = secretCipher.encrypt(connectionId, secret);
        Instant now = Instant.now(clock);
        connection.setSecretCiphertext(encrypted.ciphertext());
        connection.setSecretKeyVersion(encrypted.keyVersion());
        connection.setSecretUnreadable(false);
        connection.setSecretCreatedAt(now);
        connection.setUpdatedAt(now);
        connectionRepository.saveAndFlush(connection);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_CONNECTION_SECRET_ROTATED",
            "GITHUB_CONNECTION",
            connectionId.toString(),
            clientIp,
            Map.of("secretCreatedAt", now.toString())
        );
        return new RotateSecretResponse(secret, now);
    }

    @Transactional
    public RepositoryResponse addRepository(
        AuthenticatedUser actor,
        UUID connectionId,
        CreateRepositoryRequest req,
        String clientIp
    ) {
        ProjectEntity project = requireProject();
        GithubConnectionEntity connection = requireConnection(project.getId(), connectionId);
        String fullName = req.fullName().trim();
        if (!REPOSITORY_FULL_NAME.matcher(fullName).matches()) {
            throw ApiException.badRequest(
                "invalid-repository-name",
                "Bad Request",
                "Repository full name must look like owner/repository."
            );
        }
        if (repositoryRepository.existsByConnectionIdAndGithubRepoId(connectionId, req.githubRepoId())) {
            throw ApiException.conflict(
                "github-repository-already-registered",
                "Conflict",
                "This GitHub repository is already registered on this connection."
            );
        }
        if (repositoryRepository.existsByConnectionIdAndFullNameIgnoreCase(connectionId, fullName)) {
            throw ApiException.conflict(
                "github-repository-name-conflict",
                "Conflict",
                "A repository with this full name is already registered on this connection."
            );
        }

        Instant now = Instant.now(clock);
        GithubRepositoryEntity repository = new GithubRepositoryEntity();
        repository.setId(UUID.randomUUID());
        repository.setProjectId(project.getId());
        repository.setConnectionId(connectionId);
        repository.setGithubRepoId(req.githubRepoId());
        repository.setFullName(fullName);
        repository.setCreatedAt(now);
        repository.setUpdatedAt(now);
        repositoryRepository.saveAndFlush(repository);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_REPOSITORY_CREATED",
            "GITHUB_REPOSITORY",
            repository.getId().toString(),
            clientIp,
            Map.of(
                "connectionId", connectionId.toString(),
                "githubRepoId", req.githubRepoId(),
                "fullName", fullName
            )
        );
        return toResponse(repository);
    }

    @Transactional(readOnly = true)
    public List<RepositoryResponse> listRepositories(AuthenticatedUser actor, UUID connectionId) {
        ProjectEntity project = requireProject();
        requireConnection(project.getId(), connectionId);
        return repositoryRepository.findAllByConnectionIdOrderByFullNameAsc(connectionId).stream()
            .map(this::toResponse)
            .toList();
    }

    @Transactional
    public void deleteRepository(AuthenticatedUser actor, UUID repositoryId, String clientIp) {
        ProjectEntity project = requireProject();
        GithubRepositoryEntity repository = repositoryRepository
            .findByIdAndProjectId(repositoryId, project.getId())
            .orElseThrow(() -> ApiException.notFound(
                "github-repository-not-found",
                "Not Found",
                "GitHub repository not found."
            ));
        repositoryRepository.delete(repository);
        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_REPOSITORY_DELETED",
            "GITHUB_REPOSITORY",
            repositoryId.toString(),
            clientIp,
            Map.of("fullName", repository.getFullName())
        );
    }

    /**
     * Resolves the connection for a webhook request. Unknown ids, malformed ids and disabled
     * connections all raise the same uniform 401, so probing reveals nothing.
     */
    @Transactional(readOnly = true)
    public GithubConnectionEntity requireActiveForWebhook(String rawConnectionId) {
        UUID connectionId = parseUuid(rawConnectionId);
        if (connectionId == null) {
            throw GithubWebhookRejections.unauthorized();
        }
        GithubConnectionEntity connection = connectionRepository.findById(connectionId)
            .orElseThrow(GithubWebhookRejections::unauthorized);
        if (connection.getStatus() != GithubConnectionStatus.ACTIVE) {
            throw GithubWebhookRejections.unauthorized();
        }
        return connection;
    }

    private ProjectEntity requireProject() {
        return projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.conflict(
                "project-required",
                "Conflict",
                "Create the project before configuring GitHub."
            ));
    }

    private GithubConnectionEntity requireConnection(UUID projectId, UUID connectionId) {
        return connectionRepository.findByIdAndProjectId(connectionId, projectId)
            .orElseThrow(() -> ApiException.notFound(
                "github-connection-not-found",
                "Not Found",
                "GitHub connection not found."
            ));
    }

    private String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static UUID parseUuid(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Used by the startup canary check: every connection secret becomes unreadable at once. */
    @Transactional
    public int markAllSecretsUnreadable() {
        return connectionRepository.markAllSecretUnreadable(Instant.now(clock));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean markSecretUnreadable(UUID connectionId) {
        return connectionRepository.findById(connectionId).map(conn -> {
            if (!conn.isSecretUnreadable()) {
                conn.setSecretUnreadable(true);
                conn.setUpdatedAt(Instant.now(clock));
                connectionRepository.saveAndFlush(conn);
                return true;
            }
            return false;
        }).orElse(false);
    }

    private ConnectionResponse toResponse(GithubConnectionEntity connection) {
        return new ConnectionResponse(
            connection.getId(),
            connection.getProjectId(),
            connection.getName(),
            connection.getStatus(),
            connection.isNotifyUnassignedRepoEvents(),
            connection.isSecretUnreadable(),
            "/api/v1/github/webhooks/" + connection.getId(),
            connection.getSecretCreatedAt(),
            connection.getCreatedAt(),
            connection.getUpdatedAt()
        );
    }

    private RepositoryResponse toResponse(GithubRepositoryEntity repository) {
        return new RepositoryResponse(
            repository.getId(),
            repository.getConnectionId(),
            repository.getGithubRepoId(),
            repository.getFullName(),
            repository.getCreatedAt(),
            repository.getUpdatedAt()
        );
    }
}
