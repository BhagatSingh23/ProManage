package com.promanage.github;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.web.ClientIpResolver;
import com.promanage.github.GithubConnectionDtos.ConnectionResponse;
import com.promanage.github.GithubConnectionDtos.CreateConnectionRequest;
import com.promanage.github.GithubConnectionDtos.CreateConnectionResponse;
import com.promanage.github.GithubConnectionDtos.CreateRepositoryRequest;
import com.promanage.github.GithubConnectionDtos.RepositoryResponse;
import com.promanage.github.GithubConnectionDtos.RotateSecretResponse;
import com.promanage.github.GithubConnectionDtos.UpdateConnectionRequest;
import com.promanage.github.GithubMappingDtos.MappingResponse;
import com.promanage.github.GithubMappingDtos.UpsertMappingRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/github")
@PreAuthorize("hasRole('PM')")
public class GithubAdminController {

    private final GithubConnectionService connectionService;
    private final GithubMappingService mappingService;

    public GithubAdminController(
        GithubConnectionService connectionService,
        GithubMappingService mappingService
    ) {
        this.connectionService = connectionService;
        this.mappingService = mappingService;
    }

    @PostMapping("/connections")
    @ResponseStatus(HttpStatus.CREATED)
    public CreateConnectionResponse createConnection(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody CreateConnectionRequest req,
        HttpServletRequest http
    ) {
        GithubConnectionService.CreatedConnection created =
            connectionService.createConnection(actor, req, ClientIpResolver.resolve(http));
        return new CreateConnectionResponse(created.connection(), created.secret());
    }

    @GetMapping("/connections")
    public List<ConnectionResponse> listConnections(@AuthenticationPrincipal AuthenticatedUser actor) {
        return connectionService.listConnections(actor);
    }

    @PatchMapping("/connections/{connectionId}")
    public ConnectionResponse updateConnection(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID connectionId,
        @Valid @RequestBody UpdateConnectionRequest req,
        HttpServletRequest http
    ) {
        return connectionService.updateConnection(
            actor,
            connectionId,
            req,
            ClientIpResolver.resolve(http)
        );
    }

    @DeleteMapping("/connections/{connectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteConnection(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID connectionId,
        HttpServletRequest http
    ) {
        connectionService.deleteConnection(actor, connectionId, ClientIpResolver.resolve(http));
    }

    @PostMapping("/connections/{connectionId}/rotate-secret")
    public RotateSecretResponse rotateSecret(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID connectionId,
        HttpServletRequest http
    ) {
        return connectionService.rotateSecret(actor, connectionId, ClientIpResolver.resolve(http));
    }

    @PostMapping("/connections/{connectionId}/repositories")
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryResponse addRepository(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID connectionId,
        @Valid @RequestBody CreateRepositoryRequest req,
        HttpServletRequest http
    ) {
        return connectionService.addRepository(
            actor,
            connectionId,
            req,
            ClientIpResolver.resolve(http)
        );
    }

    @GetMapping("/connections/{connectionId}/repositories")
    public List<RepositoryResponse> listRepositories(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID connectionId
    ) {
        return connectionService.listRepositories(actor, connectionId);
    }

    @DeleteMapping("/repositories/{repositoryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRepository(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID repositoryId,
        HttpServletRequest http
    ) {
        connectionService.deleteRepository(actor, repositoryId, ClientIpResolver.resolve(http));
    }

    @GetMapping("/repositories/{repositoryId}/mappings")
    public List<MappingResponse> listMappings(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID repositoryId
    ) {
        return mappingService.listMappings(actor, repositoryId);
    }

    @PutMapping("/repositories/{repositoryId}/mappings/{teamId}")
    public MappingResponse upsertMapping(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID repositoryId,
        @PathVariable UUID teamId,
        @Valid @RequestBody UpsertMappingRequest req,
        HttpServletRequest http
    ) {
        return mappingService.upsertMapping(
            actor,
            repositoryId,
            teamId,
            req,
            ClientIpResolver.resolve(http)
        );
    }

    @DeleteMapping("/repositories/{repositoryId}/mappings/{teamId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMapping(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID repositoryId,
        @PathVariable UUID teamId,
        HttpServletRequest http
    ) {
        mappingService.deleteMapping(actor, repositoryId, teamId, ClientIpResolver.resolve(http));
    }
}
