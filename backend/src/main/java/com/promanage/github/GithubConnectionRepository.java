package com.promanage.github;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GithubConnectionRepository extends JpaRepository<GithubConnectionEntity, UUID> {

    List<GithubConnectionEntity> findAllByProjectIdOrderByNameAsc(UUID projectId);

    Optional<GithubConnectionEntity> findByIdAndProjectId(UUID id, UUID projectId);

    boolean existsByProjectIdAndNameIgnoreCase(UUID projectId, String name);

    /** Flags every readable connection after an encryption-key mismatch. */
    @Modifying(clearAutomatically = true)
    @Query("""
        update GithubConnectionEntity c
        set c.secretUnreadable = true, c.updatedAt = :now
        where c.secretUnreadable = false
        """)
    int markAllSecretUnreadable(@Param("now") Instant now);
}
