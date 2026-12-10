package com.promanage.github;

import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores a webhook delivery and its routing outbox row in one Postgres transaction.
 * Either both rows exist or neither does, so a crash can never answer "duplicate" for a
 * delivery that has no outbox work queued.
 */
@Service
public class GithubIngestService {

    private static final Logger log = LoggerFactory.getLogger(GithubIngestService.class);

    private final GithubDeliveryRepository deliveryRepository;
    private final OutboxPublisher outboxPublisher;
    private final AppProperties properties;
    private final Clock clock;

    public GithubIngestService(
        GithubDeliveryRepository deliveryRepository,
        OutboxPublisher outboxPublisher,
        AppProperties properties,
        Clock clock
    ) {
        this.deliveryRepository = deliveryRepository;
        this.outboxPublisher = outboxPublisher;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @return true when this delivery is new, false when it is an idempotent duplicate
     */
    @Transactional
    public boolean ingest(
        UUID projectId,
        UUID connectionId,
        String deliveryId,
        String eventType,
        Long githubRepoId,
        String repoFullName,
        String actorLogin,
        byte[] rawBody
    ) {
        UUID deliveryRowId = UUID.randomUUID();
        boolean inserted = deliveryRepository.insertIfAbsent(new GithubDeliveryRepository.NewDelivery(
            deliveryRowId,
            projectId,
            connectionId,
            deliveryId,
            eventType,
            githubRepoId,
            truncate(repoFullName, 200),
            truncate(actorLogin, 100),
            rawBody,
            Instant.now(clock)
        ));
        if (!inserted) {
            log.debug("Duplicate GitHub delivery connectionId={} deliveryId={}", connectionId, deliveryId);
            return false;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("deliveryRowId", deliveryRowId.toString());
        payload.put("deliveryId", deliveryId);
        payload.put("eventType", eventType);

        UUID outboxEventId = outboxPublisher.enqueue(
            projectId,
            "GITHUB_DELIVERY",
            deliveryRowId.toString(),
            connectionId.toString(),
            OutboxEventType.GITHUB_DELIVERY_RECEIVED,
            payload
        );
        deliveryRepository.attachOutboxEvent(deliveryRowId, outboxEventId);
        log.info(
            "Stored GitHub delivery connectionId={} deliveryId={} eventType={} bytes={} retentionDays={}",
            connectionId,
            deliveryId,
            eventType,
            rawBody.length,
            properties.getGithub().getPayloadRetention().toDays()
        );
        return true;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
