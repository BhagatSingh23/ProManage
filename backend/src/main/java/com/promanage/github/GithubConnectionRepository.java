package com.promanage.github;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GithubConnectionRepository extends JpaRepository<GithubConnectionEntity, UUID> {

    List<GithubConnectionEntity> findAllByProjectIdOrderByNameAsc(UUID projectId);

    Optional<GithubConnectionEntity> findByIdAndProjectId(UUID id, UUID projectId);

    boolean existsByProjectIdAndNameIgnoreCase(UUID projectId, String name);
}
