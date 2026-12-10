package com.promanage.github;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GithubRepositoryJpaRepository extends JpaRepository<GithubRepositoryEntity, UUID> {

    List<GithubRepositoryEntity> findAllByConnectionIdOrderByFullNameAsc(UUID connectionId);

    List<GithubRepositoryEntity> findAllByProjectIdOrderByFullNameAsc(UUID projectId);

    Optional<GithubRepositoryEntity> findByIdAndProjectId(UUID id, UUID projectId);

    boolean existsByConnectionIdAndGithubRepoId(UUID connectionId, Long githubRepoId);

    java.util.Optional<GithubRepositoryEntity> findByConnectionIdAndGithubRepoId(UUID connectionId, Long githubRepoId);

    boolean existsByConnectionIdAndFullNameIgnoreCase(UUID connectionId, String fullName);

    long countByConnectionId(UUID connectionId);
}
