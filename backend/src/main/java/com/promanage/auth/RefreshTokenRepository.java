package com.promanage.auth;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshTokenEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RefreshTokenEntity r WHERE r.tokenHash = :tokenHash")
    Optional<RefreshTokenEntity> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    Optional<RefreshTokenEntity> findByTokenHash(String tokenHash);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE RefreshTokenEntity r
        SET r.revokedAt = :revokedAt,
            r.revokeReason = :reason
        WHERE r.familyId = :familyId AND r.revokedAt IS NULL
        """)
    int revokeFamily(
        @Param("familyId") UUID familyId,
        @Param("revokedAt") Instant revokedAt,
        @Param("reason") String reason
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE RefreshTokenEntity r
        SET r.revokedAt = :revokedAt,
            r.revokeReason = :reason
        WHERE r.userId = :userId AND r.revokedAt IS NULL
        """)
    int revokeAllByUserId(
        @Param("userId") UUID userId,
        @Param("revokedAt") Instant revokedAt,
        @Param("reason") String reason
    );
}
