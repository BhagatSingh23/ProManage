package com.promanage.team;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TeamMembershipRepository extends JpaRepository<TeamMembershipEntity, UUID> {

    List<TeamMembershipEntity> findByTeamIdAndStatusOrderByCreatedAtAsc(
        UUID teamId,
        TeamMembershipStatus status
    );

    List<TeamMembershipEntity> findByTeamIdInAndStatusOrderByCreatedAtAsc(
        List<UUID> teamIds,
        TeamMembershipStatus status
    );

    Optional<TeamMembershipEntity> findByTeamIdAndEmployeeIdAndStatus(
        UUID teamId,
        UUID employeeId,
        TeamMembershipStatus status
    );

    Optional<TeamMembershipEntity> findByTeamIdAndRoleAndStatus(
        UUID teamId,
        TeamRole role,
        TeamMembershipStatus status
    );

    List<TeamMembershipEntity> findAllByEmployeeIdAndStatus(
        UUID employeeId,
        TeamMembershipStatus status
    );

    List<TeamMembershipEntity> findAllByEmployeeIdAndRoleAndStatus(
        UUID employeeId,
        TeamRole role,
        TeamMembershipStatus status
    );

    @Query("""
        SELECT COUNT(m) > 0
        FROM TeamMembershipEntity m
        JOIN TeamEntity t ON t.id = m.teamId
        WHERE m.employeeId = :employeeId
          AND m.role = com.promanage.team.TeamRole.LEAD
          AND m.status = com.promanage.team.TeamMembershipStatus.ACTIVE
          AND t.status = com.promanage.team.TeamStatus.ACTIVE
        """)
    boolean isActiveLeadOfAnyActiveTeam(@Param("employeeId") UUID employeeId);

    boolean existsByEmployeeIdAndRoleAndStatus(
        UUID employeeId,
        TeamRole role,
        TeamMembershipStatus status
    );
}
