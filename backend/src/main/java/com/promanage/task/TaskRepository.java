package com.promanage.task;

import java.util.Collection;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskRepository extends JpaRepository<TaskEntity, UUID> {

    @Query("""
        SELECT t FROM TaskEntity t
        WHERE t.teamId IN :teamIds
          AND (:status IS NULL OR t.status = :status)
          AND (:priority IS NULL OR t.priority = :priority)
          AND (:assigneeEmployeeId IS NULL OR t.assigneeEmployeeId = :assigneeEmployeeId)
        ORDER BY t.updatedAt DESC, t.id DESC
        """)
    Page<TaskEntity> findFiltered(
        @Param("teamIds") Collection<UUID> teamIds,
        @Param("status") TaskStatus status,
        @Param("priority") TaskPriority priority,
        @Param("assigneeEmployeeId") UUID assigneeEmployeeId,
        Pageable pageable
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM TaskEntity t WHERE t.teamId = :teamId")
    int deleteByTeamId(@Param("teamId") UUID teamId);

    long countByTeamId(UUID teamId);
}
