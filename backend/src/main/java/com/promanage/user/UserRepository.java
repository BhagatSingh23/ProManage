package com.promanage.user;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByEmailIgnoreCase(String email);

    Optional<UserEntity> findByActivationTokenHash(String activationTokenHash);

    Optional<UserEntity> findByPasswordResetTokenHash(String passwordResetTokenHash);

    boolean existsByGlobalRole(GlobalRole globalRole);
}
