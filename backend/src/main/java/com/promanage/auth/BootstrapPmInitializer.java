package com.promanage.auth;

import com.promanage.common.audit.AuditService;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.config.AppProperties;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import com.promanage.user.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Component
public class BootstrapPmInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapPmInitializer.class);

    private final AppProperties properties;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final Clock clock;

    public BootstrapPmInitializer(
        AppProperties properties,
        UserRepository userRepository,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        Clock clock
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String rawEmail = properties.getBootstrap().getPmEmail();
        if (!StringUtils.hasText(rawEmail)) {
            return;
        }
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByGlobalRole(GlobalRole.PM) || userRepository.findByEmailIgnoreCase(email).isPresent()) {
            return;
        }

        Instant now = Instant.now(clock);
        UUID userId = UUID.randomUUID();
        UserEntity pm = new UserEntity();
        pm.setId(userId);
        pm.setEmail(email);
        pm.setFullName(
            StringUtils.hasText(properties.getBootstrap().getPmFullName())
                ? properties.getBootstrap().getPmFullName().trim()
                : "Project Manager"
        );
        pm.setGlobalRole(GlobalRole.PM);
        pm.setStatus(UserStatus.PENDING_ACTIVATION);
        pm.setCreatedAt(now);
        pm.setUpdatedAt(now);
        userRepository.saveAndFlush(pm);

        auditService.record(
            null,
            userId,
            email,
            "PM_BOOTSTRAP_SEEDED",
            "USER",
            userId.toString(),
            null,
            Map.of("globalRole", GlobalRole.PM.name())
        );

        outboxPublisher.enqueue(
            null,
            "USER",
            userId.toString(),
            userId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", userId.toString())
        );

        log.info("Seeded initial PENDING_ACTIVATION PM user {} ({})", userId, email);
    }
}
