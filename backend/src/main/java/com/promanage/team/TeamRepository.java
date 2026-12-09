package com.promanage.team;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TeamRepository extends JpaRepository<TeamEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TeamEntity t WHERE t.id = :id")
    Optional<TeamEntity> findByIdForUpdate(@Param("id") UUID id);

    List<TeamEntity> findAllByProjectIdOrderByNameAsc(UUID projectId);

    @Query("""
        SELECT t FROM TeamEntity t
        WHERE t.projectId = :projectId
          AND (:includeArchived = true OR t.status = com.promanage.team.TeamStatus.ACTIVE)
          AND (:isPm = true OR EXISTS (
              SELECT 1 FROM TeamMembershipEntity m
              WHERE m.teamId = t.id
                AND m.employeeId = :employeeId
                AND m.status = com.promanage.team.TeamMembershipStatus.ACTIVE
          ))
        ORDER BY t.name ASC
        """)
    Page<TeamEntity> findVisibleTeams(
        @Param("projectId") UUID projectId,
        @Param("isPm") boolean isPm,
        @Param("employeeId") UUID employeeId,
        @Param("includeArchived") boolean includeArchived,
        Pageable pageable
    );
}
