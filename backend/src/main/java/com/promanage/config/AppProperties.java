package com.promanage.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Security security = new Security();
    private Bootstrap bootstrap = new Bootstrap();
    private Mail mail = new Mail();
    private Outbox outbox = new Outbox();
    private Chat chat = new Chat();
    private Github github = new Github();

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public Bootstrap getBootstrap() {
        return bootstrap;
    }

    public void setBootstrap(Bootstrap bootstrap) {
        this.bootstrap = bootstrap;
    }

    public Mail getMail() {
        return mail;
    }

    public void setMail(Mail mail) {
        this.mail = mail;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    public void setOutbox(Outbox outbox) {
        this.outbox = outbox;
    }

    public Chat getChat() {
        return chat;
    }

    public void setChat(Chat chat) {
        this.chat = chat;
    }

    public Github getGithub() {
        return github;
    }

    public void setGithub(Github github) {
        this.github = github;
    }

    public static class Github {
        private String secretEncryptionKey;
        private int secretKeyVersion = 1;
        private Duration payloadRetention = Duration.ofDays(90);
        private Duration dedupeRetention = Duration.ofDays(400);
        private Duration eventRetention = Duration.ofDays(90);
        private Duration retentionCleanupInterval = Duration.ofHours(1);
        private Duration ingestSweepInterval = Duration.ofSeconds(60);
        private Duration ingestStaleTimeout = Duration.ofMinutes(2);
        private Webhook webhook = new Webhook();

        public String getSecretEncryptionKey() {
            return secretEncryptionKey;
        }

        public void setSecretEncryptionKey(String secretEncryptionKey) {
            this.secretEncryptionKey = secretEncryptionKey;
        }

        public int getSecretKeyVersion() {
            return secretKeyVersion;
        }

        public void setSecretKeyVersion(int secretKeyVersion) {
            this.secretKeyVersion = secretKeyVersion;
        }

        public Duration getPayloadRetention() {
            return payloadRetention;
        }

        public void setPayloadRetention(Duration payloadRetention) {
            this.payloadRetention = payloadRetention;
        }

        public Duration getDedupeRetention() {
            return dedupeRetention;
        }

        public void setDedupeRetention(Duration dedupeRetention) {
            this.dedupeRetention = dedupeRetention;
        }

        public Duration getEventRetention() {
            return eventRetention;
        }

        public void setEventRetention(Duration eventRetention) {
            this.eventRetention = eventRetention;
        }

        public Duration getRetentionCleanupInterval() {
            return retentionCleanupInterval;
        }

        public void setRetentionCleanupInterval(Duration retentionCleanupInterval) {
            this.retentionCleanupInterval = retentionCleanupInterval;
        }

        public Duration getIngestSweepInterval() {
            return ingestSweepInterval;
        }

        public void setIngestSweepInterval(Duration ingestSweepInterval) {
            this.ingestSweepInterval = ingestSweepInterval;
        }

        public Duration getIngestStaleTimeout() {
            return ingestStaleTimeout;
        }

        public void setIngestStaleTimeout(Duration ingestStaleTimeout) {
            this.ingestStaleTimeout = ingestStaleTimeout;
        }

        public Webhook getWebhook() {
            return webhook;
        }

        public void setWebhook(Webhook webhook) {
            this.webhook = webhook;
        }

        public static class Webhook {
            private long maxPayloadBytes = 5L * 1024 * 1024;
            private RateLimit rateLimit = new RateLimit();

            public long getMaxPayloadBytes() {
                return maxPayloadBytes;
            }

            public void setMaxPayloadBytes(long maxPayloadBytes) {
                this.maxPayloadBytes = maxPayloadBytes;
            }

            public RateLimit getRateLimit() {
                return rateLimit;
            }

            public void setRateLimit(RateLimit rateLimit) {
                this.rateLimit = rateLimit;
            }
        }

        public static class RateLimit {
            private int maxPerConnectionPerMinute = 600;
            private int maxPerIpPerMinute = 120;

            public int getMaxPerConnectionPerMinute() {
                return maxPerConnectionPerMinute;
            }

            public void setMaxPerConnectionPerMinute(int maxPerConnectionPerMinute) {
                this.maxPerConnectionPerMinute = maxPerConnectionPerMinute;
            }

            public int getMaxPerIpPerMinute() {
                return maxPerIpPerMinute;
            }

            public void setMaxPerIpPerMinute(int maxPerIpPerMinute) {
                this.maxPerIpPerMinute = maxPerIpPerMinute;
            }
        }
    }

    public static class Security {
        private Jwt jwt = new Jwt();
        private Tokens tokens = new Tokens();
        private LoginRateLimit loginRateLimit = new LoginRateLimit();
        private java.util.List<String> trustedProxies = java.util.List.of();

        public java.util.List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(java.util.List<String> trustedProxies) {
            this.trustedProxies = trustedProxies == null ? java.util.List.of() : trustedProxies;
        }

        public Jwt getJwt() {
            return jwt;
        }

        public void setJwt(Jwt jwt) {
            this.jwt = jwt;
        }

        public Tokens getTokens() {
            return tokens;
        }

        public void setTokens(Tokens tokens) {
            this.tokens = tokens;
        }

        public LoginRateLimit getLoginRateLimit() {
            return loginRateLimit;
        }

        public void setLoginRateLimit(LoginRateLimit loginRateLimit) {
            this.loginRateLimit = loginRateLimit;
        }
    }

    public static class Jwt {
        private String secret;
        private String issuer = "promanage";
        private Duration accessTokenTtl = Duration.ofMinutes(15);
        private Duration refreshTokenTtl = Duration.ofDays(14);
        private Duration refreshGraceWindow = Duration.ofSeconds(10);

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public Duration getAccessTokenTtl() {
            return accessTokenTtl;
        }

        public void setAccessTokenTtl(Duration accessTokenTtl) {
            this.accessTokenTtl = accessTokenTtl;
        }

        public Duration getRefreshTokenTtl() {
            return refreshTokenTtl;
        }

        public void setRefreshTokenTtl(Duration refreshTokenTtl) {
            this.refreshTokenTtl = refreshTokenTtl;
        }

        public Duration getRefreshGraceWindow() {
            return refreshGraceWindow;
        }

        public void setRefreshGraceWindow(Duration refreshGraceWindow) {
            this.refreshGraceWindow = refreshGraceWindow;
        }
    }

    public static class Tokens {
        private Duration activationTtl = Duration.ofHours(24);
        private Duration passwordResetTtl = Duration.ofHours(1);

        public Duration getActivationTtl() {
            return activationTtl;
        }

        public void setActivationTtl(Duration activationTtl) {
            this.activationTtl = activationTtl;
        }

        public Duration getPasswordResetTtl() {
            return passwordResetTtl;
        }

        public void setPasswordResetTtl(Duration passwordResetTtl) {
            this.passwordResetTtl = passwordResetTtl;
        }
    }

    public static class LoginRateLimit {
        private int maxAttempts = 10;
        private Duration window = Duration.ofMinutes(1);

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getWindow() {
            return window;
        }

        public void setWindow(Duration window) {
            this.window = window;
        }
    }

    public static class Bootstrap {
        private String pmEmail;
        private String pmFullName = "Project Manager";

        public String getPmEmail() {
            return pmEmail;
        }

        public void setPmEmail(String pmEmail) {
            this.pmEmail = pmEmail;
        }

        public String getPmFullName() {
            return pmFullName;
        }

        public void setPmFullName(String pmFullName) {
            this.pmFullName = pmFullName;
        }
    }

    public static class Mail {
        private String from = "noreply@promanage.local";

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }
    }

    public static class Outbox {
        private String dispatcher = "redis";
        private Duration pollInterval = Duration.ofSeconds(2);
        private int batchSize = 20;
        private Duration visibilityTimeout = Duration.ofSeconds(60);
        private int maxAttempts = 5;
        private Duration baseBackoff = Duration.ofSeconds(5);
        private Duration maxBackoff = Duration.ofMinutes(5);
        private Redis redis = new Redis();

        public String getDispatcher() {
            return dispatcher;
        }

        public void setDispatcher(String dispatcher) {
            this.dispatcher = dispatcher;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public Duration getVisibilityTimeout() {
            return visibilityTimeout;
        }

        public void setVisibilityTimeout(Duration visibilityTimeout) {
            this.visibilityTimeout = visibilityTimeout;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getBaseBackoff() {
            return baseBackoff;
        }

        public void setBaseBackoff(Duration baseBackoff) {
            this.baseBackoff = baseBackoff;
        }

        public Duration getMaxBackoff() {
            return maxBackoff;
        }

        public void setMaxBackoff(Duration maxBackoff) {
            this.maxBackoff = maxBackoff;
        }

        public Redis getRedis() {
            return redis;
        }

        public void setRedis(Redis redis) {
            this.redis = redis;
        }
    }

    public static class Redis {
        private int shardCount = 8;
        private String streamPrefix = "promanage:outbox:shard";
        private String dlqStream = "promanage:outbox:dlq";
        private String consumerGroup = "promanage-workers";
        private String consumerName;
        private Duration leaseTtl = Duration.ofSeconds(15);
        private Duration consumerPollInterval = Duration.ofMillis(250);
        private Duration staleConsumerTimeout = Duration.ofHours(1);
        private Duration staleConsumerCleanupInterval = Duration.ofMinutes(15);
        private Duration publishedStaleTimeout = Duration.ofSeconds(60);
        private Duration publishedSweepInterval = Duration.ofSeconds(30);
        private Duration processedEventsRetention = Duration.ofDays(7);
        private Duration processedEventsCleanupInterval = Duration.ofHours(1);

        public int getShardCount() {
            return shardCount;
        }

        public void setShardCount(int shardCount) {
            this.shardCount = shardCount;
        }

        public String getStreamPrefix() {
            return streamPrefix;
        }

        public void setStreamPrefix(String streamPrefix) {
            this.streamPrefix = streamPrefix;
        }

        public String getDlqStream() {
            return dlqStream;
        }

        public void setDlqStream(String dlqStream) {
            this.dlqStream = dlqStream;
        }

        public String getConsumerGroup() {
            return consumerGroup;
        }

        public void setConsumerGroup(String consumerGroup) {
            this.consumerGroup = consumerGroup;
        }

        public String getConsumerName() {
            return consumerName;
        }

        public void setConsumerName(String consumerName) {
            this.consumerName = consumerName;
        }

        public Duration getStaleConsumerTimeout() {
            return staleConsumerTimeout;
        }

        public void setStaleConsumerTimeout(Duration staleConsumerTimeout) {
            this.staleConsumerTimeout = staleConsumerTimeout;
        }

        public Duration getStaleConsumerCleanupInterval() {
            return staleConsumerCleanupInterval;
        }

        public void setStaleConsumerCleanupInterval(Duration staleConsumerCleanupInterval) {
            this.staleConsumerCleanupInterval = staleConsumerCleanupInterval;
        }

        public Duration getLeaseTtl() {
            return leaseTtl;
        }

        public void setLeaseTtl(Duration leaseTtl) {
            this.leaseTtl = leaseTtl;
        }

        public Duration getConsumerPollInterval() {
            return consumerPollInterval;
        }

        public void setConsumerPollInterval(Duration consumerPollInterval) {
            this.consumerPollInterval = consumerPollInterval;
        }

        public Duration getPublishedStaleTimeout() {
            return publishedStaleTimeout;
        }

        public void setPublishedStaleTimeout(Duration publishedStaleTimeout) {
            this.publishedStaleTimeout = publishedStaleTimeout;
        }

        public Duration getPublishedSweepInterval() {
            return publishedSweepInterval;
        }

        public void setPublishedSweepInterval(Duration publishedSweepInterval) {
            this.publishedSweepInterval = publishedSweepInterval;
        }

        public Duration getProcessedEventsRetention() {
            return processedEventsRetention;
        }

        public void setProcessedEventsRetention(Duration processedEventsRetention) {
            this.processedEventsRetention = processedEventsRetention;
        }

        public Duration getProcessedEventsCleanupInterval() {
            return processedEventsCleanupInterval;
        }

        public void setProcessedEventsCleanupInterval(Duration processedEventsCleanupInterval) {
            this.processedEventsCleanupInterval = processedEventsCleanupInterval;
        }
    }

    public static class Chat {
        private Duration reconcileSweepInterval = Duration.ofSeconds(60);
        private int maxMessageBodyLength = 4000;
        private int defaultPageSize = 50;
        private int maxPageSize = 100;
        private Duration unreadCacheTtl = Duration.ofMinutes(5);
        private Duration membershipCacheTtl = Duration.ofSeconds(30);
        private RateLimit rateLimit = new RateLimit();
        private Ws ws = new Ws();

        public Duration getReconcileSweepInterval() {
            return reconcileSweepInterval;
        }

        public void setReconcileSweepInterval(Duration reconcileSweepInterval) {
            this.reconcileSweepInterval = reconcileSweepInterval;
        }

        public int getMaxMessageBodyLength() {
            return maxMessageBodyLength;
        }

        public void setMaxMessageBodyLength(int maxMessageBodyLength) {
            this.maxMessageBodyLength = maxMessageBodyLength;
        }

        public int getDefaultPageSize() {
            return defaultPageSize;
        }

        public void setDefaultPageSize(int defaultPageSize) {
            this.defaultPageSize = defaultPageSize;
        }

        public int getMaxPageSize() {
            return maxPageSize;
        }

        public void setMaxPageSize(int maxPageSize) {
            this.maxPageSize = maxPageSize;
        }

        public Duration getUnreadCacheTtl() {
            return unreadCacheTtl;
        }

        public void setUnreadCacheTtl(Duration unreadCacheTtl) {
            this.unreadCacheTtl = unreadCacheTtl;
        }

        public Duration getMembershipCacheTtl() {
            return membershipCacheTtl;
        }

        public void setMembershipCacheTtl(Duration membershipCacheTtl) {
            this.membershipCacheTtl = membershipCacheTtl;
        }

        public RateLimit getRateLimit() {
            return rateLimit;
        }

        public void setRateLimit(RateLimit rateLimit) {
            this.rateLimit = rateLimit;
        }

        public Ws getWs() {
            return ws;
        }

        public void setWs(Ws ws) {
            this.ws = ws;
        }

        public static class RateLimit {
            private int maxMessages = 30;
            private Duration window = Duration.ofSeconds(60);

            public int getMaxMessages() {
                return maxMessages;
            }

            public void setMaxMessages(int maxMessages) {
                this.maxMessages = maxMessages;
            }

            public Duration getWindow() {
                return window;
            }

            public void setWindow(Duration window) {
                this.window = window;
            }
        }

        public static class Ws {
            private Duration ticketTtl = Duration.ofSeconds(30);
            private Duration authTimeout = Duration.ofSeconds(5);
            private Duration heartbeatInterval = Duration.ofSeconds(25);
            private Duration revalidationInterval = Duration.ofSeconds(30);
            private Duration idleTimeout = Duration.ofSeconds(120);
            private int maxFrameBytes = 65536;
            private int maxSessionsPerUser = 5;
            private Duration sendTimeLimit = Duration.ofSeconds(10);
            private int sendBufferSizeLimit = 524288;
            private String pubsubPrefix = "promanage:chat:ws";
            private Duration pubsubRecoveryInterval = Duration.ofSeconds(1);

            public Duration getTicketTtl() {
                return ticketTtl;
            }

            public void setTicketTtl(Duration ticketTtl) {
                this.ticketTtl = ticketTtl;
            }

            public Duration getAuthTimeout() {
                return authTimeout;
            }

            public void setAuthTimeout(Duration authTimeout) {
                this.authTimeout = authTimeout;
            }

            public Duration getHeartbeatInterval() {
                return heartbeatInterval;
            }

            public void setHeartbeatInterval(Duration heartbeatInterval) {
                this.heartbeatInterval = heartbeatInterval;
            }

            public Duration getRevalidationInterval() {
                return revalidationInterval;
            }

            public void setRevalidationInterval(Duration revalidationInterval) {
                this.revalidationInterval = revalidationInterval;
            }

            public Duration getIdleTimeout() {
                return idleTimeout;
            }

            public void setIdleTimeout(Duration idleTimeout) {
                this.idleTimeout = idleTimeout;
            }

            public int getMaxFrameBytes() {
                return maxFrameBytes;
            }

            public void setMaxFrameBytes(int maxFrameBytes) {
                this.maxFrameBytes = maxFrameBytes;
            }

            public int getMaxSessionsPerUser() {
                return maxSessionsPerUser;
            }

            public void setMaxSessionsPerUser(int maxSessionsPerUser) {
                this.maxSessionsPerUser = maxSessionsPerUser;
            }

            public Duration getSendTimeLimit() {
                return sendTimeLimit;
            }

            public void setSendTimeLimit(Duration sendTimeLimit) {
                this.sendTimeLimit = sendTimeLimit;
            }

            public int getSendBufferSizeLimit() {
                return sendBufferSizeLimit;
            }

            public void setSendBufferSizeLimit(int sendBufferSizeLimit) {
                this.sendBufferSizeLimit = sendBufferSizeLimit;
            }

            public String getPubsubPrefix() {
                return pubsubPrefix;
            }

            public void setPubsubPrefix(String pubsubPrefix) {
                this.pubsubPrefix = pubsubPrefix;
            }

            public Duration getPubsubRecoveryInterval() {
                return pubsubRecoveryInterval;
            }

            public void setPubsubRecoveryInterval(Duration pubsubRecoveryInterval) {
                this.pubsubRecoveryInterval = pubsubRecoveryInterval;
            }
        }
    }
}
