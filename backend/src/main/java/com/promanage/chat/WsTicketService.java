package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.config.AppProperties;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import com.promanage.user.UserStatus;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Issues and atomically consumes short-lived single-use WebSocket authentication tickets via Redis {@code GETDEL}.
 */
@Service
public class WsTicketService {

    private static final String TICKET_KEY_PREFIX = "promanage:ws:ticket:";
    private static final SecureRandom RANDOM = new SecureRandom();

    public record WsTicketResponse(String ticket, Instant expiresAt) {}

    private final StringRedisTemplate redisTemplate;
    private final UserRepository userRepository;
    private final AppProperties properties;
    private final Clock clock;

    public WsTicketService(
        StringRedisTemplate redisTemplate,
        UserRepository userRepository,
        AppProperties properties,
        Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.userRepository = userRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public WsTicketResponse issueTicket(AuthenticatedUser actor) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        Duration ttl = properties.getChat().getWs().getTicketTtl();
        redisTemplate.opsForValue().set(TICKET_KEY_PREFIX + ticket, actor.userId().toString(), ttl);
        return new WsTicketResponse(ticket, Instant.now(clock).plus(ttl));
    }

    public Optional<UserEntity> consumeTicket(String ticket) {
        if (!StringUtils.hasText(ticket)) {
            return Optional.empty();
        }
        String rawUserId = redisTemplate.opsForValue().getAndDelete(TICKET_KEY_PREFIX + ticket.trim());
        if (!StringUtils.hasText(rawUserId)) {
            return Optional.empty();
        }
        try {
            UUID userId = UUID.fromString(rawUserId.trim());
            return userRepository.findById(userId)
                .filter(u -> u.getStatus() == UserStatus.ACTIVE);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
