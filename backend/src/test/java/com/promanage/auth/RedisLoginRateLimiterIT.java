package com.promanage.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import com.promanage.support.IntegrationTestSupport;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@Import(IntegrationTestSupport.TestMailConfig.class)
class RedisLoginRateLimiterIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("loginrl");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.security.login-rate-limit.max-attempts", () -> 3);
        registry.add("app.security.login-rate-limit.window", () -> "1s");
    }

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AppProperties properties;

    @Test
    void enforcesLimitAcrossInstancesEvictsAfterTtlAndFailsOpenWhenRedisUnavailable() {
        RedisLoginRateLimiter instanceA = new RedisLoginRateLimiter(redisTemplate, properties);
        RedisLoginRateLimiter instanceB = new RedisLoginRateLimiter(redisTemplate, properties);
        instanceA.reset();

        String ip = "10.0.0.99";
        String email = "multi-instance@promanage.test";

        // 2 attempts on instance A + 1 attempt on instance B -> allowed; 4th on B -> 429
        instanceA.checkAndConsume(ip, email);
        instanceA.checkAndConsume(ip, email);
        instanceB.checkAndConsume(ip, email);

        assertThatThrownBy(() -> instanceB.checkAndConsume(ip, email))
            .isInstanceOf(ApiException.class)
            .satisfies(ex -> {
                ApiException apiEx = (ApiException) ex;
                assertThat(apiEx.getStatus().value()).isEqualTo(429);
                assertThat(apiEx.getRetryAfterSeconds()).isGreaterThanOrEqualTo(1L);
            });

        // Wait past 1s TTL -> evicted automatically
        try {
            Thread.sleep(Duration.ofMillis(1150));
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        instanceA.checkAndConsume(ip, email);

        // Bounded in-process fallback when Redis throws DataAccessException
        StringRedisTemplate downRedis = new StringRedisTemplate() {
            @Override
            public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
                throw new QueryTimeoutException("Redis down");
            }
        };
        RedisLoginRateLimiter fallbackLimiter = new RedisLoginRateLimiter(downRedis, properties);
        String fbIp = "10.0.0.101";
        String fbEmail = "fallback@promanage.test";
        fallbackLimiter.checkAndConsume(fbIp, fbEmail);
        fallbackLimiter.checkAndConsume(fbIp, fbEmail);
        fallbackLimiter.checkAndConsume(fbIp, fbEmail);
        assertThatThrownBy(() -> fallbackLimiter.checkAndConsume(fbIp, fbEmail))
            .isInstanceOf(ApiException.class)
            .satisfies(ex -> assertThat(((ApiException) ex).getStatus().value()).isEqualTo(429));

        // Pre-existing key without TTL (PTTL == -1) gets an expiration assigned
        instanceA.reset();
        String noTtlIp = "10.0.0.100";
        String noTtlEmail = "nottl@promanage.test";
        instanceA.checkAndConsume(noTtlIp, noTtlEmail);
        var keys = redisTemplate.keys("promanage:login:ratelimit:*");
        assertThat(keys).hasSize(1);
        String key = keys.iterator().next();
        redisTemplate.persist(key);
        assertThat(redisTemplate.getExpire(key)).isEqualTo(-1L);

        instanceA.checkAndConsume(noTtlIp, noTtlEmail);
        assertThat(redisTemplate.getExpire(key, TimeUnit.MILLISECONDS)).isGreaterThan(0L);
    }
}
