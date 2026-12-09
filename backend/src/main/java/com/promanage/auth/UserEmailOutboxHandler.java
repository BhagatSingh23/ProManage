package com.promanage.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.mail.EmailSender;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.config.AppProperties;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import com.promanage.user.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class UserEmailOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(UserEmailOutboxHandler.class);

    private final ObjectMapper objectMapper;
    private final UserRepository userRepository;
    private final TokenCodec tokenCodec;
    private final EmailSender emailSender;
    private final AppProperties properties;
    private final Clock clock;

    public UserEmailOutboxHandler(
        ObjectMapper objectMapper,
        UserRepository userRepository,
        TokenCodec tokenCodec,
        EmailSender emailSender,
        AppProperties properties,
        Clock clock
    ) {
        this.objectMapper = objectMapper;
        this.userRepository = userRepository;
        this.tokenCodec = tokenCodec;
        this.emailSender = emailSender;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public boolean supports(String eventType) {
        return OutboxEventType.USER_ACTIVATION_EMAIL.equals(eventType)
            || OutboxEventType.PASSWORD_RESET_EMAIL.equals(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        UUID userId = extractUserId(event.payloadJson());
        UserEntity user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            log.warn("Skipping {} outbox event {}: user {} not found", event.eventType(), event.id(), userId);
            return;
        }

        Instant now = Instant.now(clock);
        if (OutboxEventType.USER_ACTIVATION_EMAIL.equals(event.eventType())) {
            if (user.getStatus() != UserStatus.PENDING_ACTIVATION) {
                log.info("Skipping activation email for user {} in status {}", userId, user.getStatus());
                return;
            }
            String rawToken = tokenCodec.generateOpaqueToken();
            user.setActivationTokenHash(tokenCodec.sha256Hex(rawToken));
            user.setActivationTokenExpiresAt(now.plus(properties.getSecurity().getTokens().getActivationTtl()));
            user.setUpdatedAt(now);
            userRepository.save(user);

            String body = """
                Welcome to ProManage!

                Use the following single-use activation token in the ProManage app to activate your account and set your password:

                %s

                This token expires in %d hours.
                """.formatted(rawToken, properties.getSecurity().getTokens().getActivationTtl().toHours());
            emailSender.send(user.getEmail(), "Activate your ProManage account", body);
            return;
        }

        if (OutboxEventType.PASSWORD_RESET_EMAIL.equals(event.eventType())) {
            if (user.getStatus() != UserStatus.ACTIVE) {
                log.info("Skipping password reset email for user {} in status {}", userId, user.getStatus());
                return;
            }
            String rawToken = tokenCodec.generateOpaqueToken();
            user.setPasswordResetTokenHash(tokenCodec.sha256Hex(rawToken));
            user.setPasswordResetTokenExpiresAt(now.plus(properties.getSecurity().getTokens().getPasswordResetTtl()));
            user.setUpdatedAt(now);
            userRepository.save(user);

            String body = """
                A password reset was requested for your ProManage account.

                Use the following single-use reset token in the ProManage app to choose a new password:

                %s

                This token expires in %d minutes. If you did not request this, you can ignore this email.
                """.formatted(rawToken, properties.getSecurity().getTokens().getPasswordResetTtl().toMinutes());
            emailSender.send(user.getEmail(), "Reset your ProManage password", body);
        }
    }

    private UUID extractUserId(String payloadJson) {
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            return UUID.fromString(node.get("userId").asText());
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid user email outbox payload", ex);
        }
    }
}
