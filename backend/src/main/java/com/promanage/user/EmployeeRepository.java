package com.promanage.user;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EmployeeRepository extends JpaRepository<EmployeeEntity, UUID> {

    Optional<EmployeeEntity> findByUserId(UUID userId);

    List<EmployeeEntity> findAllByIdIn(Collection<UUID> ids);

    boolean existsByProjectIdAndEmailIgnoreCase(UUID projectId, String email);

    boolean existsByProjectIdAndGithubUsernameIgnoreCase(UUID projectId, String githubUsername);

    java.util.Optional<EmployeeEntity> findByProjectIdAndGithubUsernameIgnoreCase(UUID projectId, String githubUsername);

    @Query("""
        SELECT e FROM EmployeeEntity e
        WHERE e.projectId = :projectId
          AND (:status IS NULL OR e.status = :status)
          AND (
              :query = ''
              OR LOWER(e.fullName) LIKE LOWER(CONCAT('%', :query, '%'))
              OR LOWER(e.email) LIKE LOWER(CONCAT('%', :query, '%'))
              OR LOWER(COALESCE(e.department, '')) LIKE LOWER(CONCAT('%', :query, '%'))
              OR LOWER(COALESCE(e.githubUsername, '')) LIKE LOWER(CONCAT('%', :query, '%'))
          )
        ORDER BY e.fullName ASC, e.email ASC
        """)
    Page<EmployeeEntity> searchByProject(
        @Param("projectId") UUID projectId,
        @Param("status") EmployeeStatus status,
        @Param("query") String query,
        Pageable pageable
    );
}
