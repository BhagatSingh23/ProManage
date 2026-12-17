package com.promanage.support;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.promanage.common.mail.EmailSender;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;

@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    protected static final String MIGRATOR_USER = "promanage_migrator";
    protected static final String MIGRATOR_PASSWORD = "promanage_migrator_test_pw";
    protected static final String APP_USER = "promanage_app";
    protected static final String APP_PASSWORD = "promanage_app_test_pw";
    protected static final String REDIS_PASSWORD = "promanage_redis_test_pw";
    protected static final String MONGO_ROOT_USER = "promanage_mongo";
    protected static final String MONGO_ROOT_PASSWORD = "promanage_mongo_test_pw";

    protected static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("postgres")
            .withUsername(MIGRATOR_USER)
            .withPassword(MIGRATOR_PASSWORD)
            .withCommand("postgres", "-c", "max_connections=300");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> REDIS =
        new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379)
            .withCommand("redis-server", "--appendonly", "yes", "--requirepass", REDIS_PASSWORD)
            .waitingFor(Wait.forListeningPort());

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> MONGO =
        new GenericContainer<>("mongo:7.0.48")
            .withExposedPorts(27017)
            .withEnv("MONGO_INITDB_ROOT_USERNAME", MONGO_ROOT_USER)
            .withEnv("MONGO_INITDB_ROOT_PASSWORD", MONGO_ROOT_PASSWORD)
            .waitingFor(Wait.forListeningPort());

    static {
        POSTGRES.start();
        REDIS.start();
        MONGO.start();
        waitForMongoAdminReady();
        initAppRole();
    }

    private static void waitForMongoAdminReady() {
        long deadline = System.currentTimeMillis() + 30_000L;
        Exception last = null;
        while (System.currentTimeMillis() < deadline) {
            try (MongoClient client = MongoClients.create(mongoAdminUri())) {
                client.getDatabase("admin").runCommand(new Document("ping", 1));
                return;
            } catch (Exception ex) {
                last = ex;
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted waiting for Mongo", ie);
                }
            }
        }
        throw new IllegalStateException("MongoDB container did not become ready", last);
    }

    protected static String mongoAdminUri() {
        return "mongodb://" + MONGO_ROOT_USER + ":" + MONGO_ROOT_PASSWORD
            + "@" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017)
            + "/admin?authSource=admin";
    }

    private static void initAppRole() {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), MIGRATOR_USER, MIGRATOR_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("""
                DO $$
                BEGIN
                    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'promanage_app') THEN
                        CREATE ROLE promanage_app LOGIN PASSWORD 'promanage_app_test_pw';
                    END IF;
                END
                $$;
                """);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize test Postgres roles", ex);
        }
    }

    protected static String createFreshDatabase(String prefix) {
        String dbName = prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), MIGRATOR_USER, MIGRATOR_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE " + dbName + " OWNER " + MIGRATOR_USER);
            st.execute("GRANT CONNECT ON DATABASE " + dbName + " TO " + APP_USER);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to create test database " + dbName, ex);
        }
        createMongoAppUser(dbName);
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort() + "/" + dbName;
    }

    private static void createMongoAppUser(String dbName) {
        try (MongoClient client = MongoClients.create(mongoAdminUri())) {
            client.getDatabase(dbName).runCommand(
                new Document("createUser", APP_USER)
                    .append("pwd", APP_PASSWORD)
                    .append("roles", List.of(new Document("role", "readWrite").append("db", dbName)))
            );
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to create least-privilege Mongo user for " + dbName, ex);
        }
    }

    protected static void registerDatabaseProperties(DynamicPropertyRegistry registry, String jdbcUrl) {
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> APP_USER);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
        registry.add("spring.flyway.url", () -> jdbcUrl);
        registry.add("spring.flyway.user", () -> MIGRATOR_USER);
        registry.add("spring.flyway.password", () -> MIGRATOR_PASSWORD);
        String dbTag = jdbcUrl.substring(jdbcUrl.lastIndexOf('/') + 1);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
        String mongoUri = "mongodb://" + APP_USER + ":" + APP_PASSWORD
            + "@" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017)
            + "/" + dbTag + "?authSource=" + dbTag;
        registry.add("spring.mongodb.uri", () -> mongoUri);
        registry.add("spring.data.mongodb.uri", () -> mongoUri);
        registry.add("app.outbox.redis.stream-prefix", () -> "promanage:test:" + dbTag + ":shard");
        registry.add("app.outbox.redis.dlq-stream", () -> "promanage:test:" + dbTag + ":dlq");
        // One Redis instance is shared by every test class, so endpoint rate-limit
        // buckets are namespaced per database. Real limits are covered by
        // PublicEndpointRateLimitIT, which sets its own values.
        registry.add("app.security.endpoint-rate-limit-key-prefix", () ->
            "promanage:test:" + dbTag + ":ratelimit:");
    }

    @TestConfiguration
    public static class TestMailConfig {
        @Bean
        @Primary
        public CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }
}
