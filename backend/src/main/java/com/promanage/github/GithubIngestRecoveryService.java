package com.promanage.github;

import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Safety net for deliveries that are {@code RECEIVED} but have no live routing work: either
 * they never got an outbox row, or their outbox event already finished. The second case is how
 * deliveries ingested during Phase 4a-i (ping acknowledgement only) get routed after Phase
 * 4a-ii shipped routing. Rows are locked, re-enqueued and re-pointed at the new outbox event in
 * one transaction.
 */
@Service
public class GithubIngestRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(GithubIngestRecoveryService.class);
    private static final int BATCH_SIZE = 50;

    private final GithubDeliveryRepository deliveryRepository;
    private final OutboxPublisher outboxPublisher;
    private final AppProperties properties;
    private final Clock clock;

    public GithubIngestRecoveryService(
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

    @Transactional
    public int requeueStuckDeliveries() {
        Instant cutoff = Instant.now(clock).minus(properties.getGithub().getIngestStaleTimeout());
        List<GithubDeliveryRepository.DeliveryRow> rows = deliveryRepository.lockStuckReceived(cutoff, BATCH_SIZE);
        for (GithubDeliveryRepository.DeliveryRow row : rows) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("deliveryRowId", row.id().toString());
            payload.put("deliveryId", row.deliveryId());
            payload.put("eventType", row.eventType());
            var outboxEventId = outboxPublisher.enqueue(
                row.projectId(),
                "GITHUB_DELIVERY",
                row.id().toString(),
                row.connectionId().toString(),
                OutboxEventType.GITHUB_DELIVERY_RECEIVED,
                payload
            );
            deliveryRepository.attachOutboxEvent(row.id(), outboxEventId);
            log.warn(
                "Re-enqueued GitHub delivery without live routing work deliveryRowId={} previousOutboxEventId={}",
                row.id(),
                row.outboxEventId()
            );
        }
        return rows.size();
    }
}
