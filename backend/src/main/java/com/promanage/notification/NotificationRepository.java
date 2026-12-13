package com.promanage.notification;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<NotificationEntity, UUID> {

    @Query("""
        SELECT n FROM NotificationEntity n
        WHERE n.userId = :userId
          AND (:unreadOnly = false OR n.readAt IS NULL)
        ORDER BY n.createdAt DESC, n.id DESC
        """)
    Page<NotificationEntity> findForUser(
        @Param("userId") UUID userId,
        @Param("unreadOnly") boolean unreadOnly,
        Pageable pageable
    );

    long countByUserIdAndReadAtIsNull(UUID userId);

    Optional<NotificationEntity> findByIdAndUserId(UUID id, UUID userId);

    @Modifying
    @Query("UPDATE NotificationEntity n SET n.readAt = :now WHERE n.userId = :userId AND n.readAt IS NULL")
    int markAllRead(@Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying
    @Query("""
        UPDATE NotificationEntity n
        SET n.readAt = :now
        WHERE n.userId = :userId
          AND n.kind = :kind
          AND n.linkRoute = :linkRoute
          AND n.readAt IS NULL
        """)
    int markKindAndLinkRead(
        @Param("userId") UUID userId,
        @Param("kind") String kind,
        @Param("linkRoute") String linkRoute,
        @Param("now") Instant now
    );
}
