package com.promanage.project;

import com.promanage.user.GlobalRole;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProjectMembershipRepository extends JpaRepository<ProjectMembershipEntity, UUID> {

    Optional<ProjectMembershipEntity> findByProjectIdAndUserId(UUID projectId, UUID userId);

    Optional<ProjectMembershipEntity> findFirstByUserIdAndStatusOrderByCreatedAtAsc(
        UUID userId,
        MembershipStatus status
    );

    Optional<ProjectMembershipEntity> findByProjectIdAndRoleAndStatus(
        UUID projectId,
        GlobalRole role,
        MembershipStatus status
    );
}
