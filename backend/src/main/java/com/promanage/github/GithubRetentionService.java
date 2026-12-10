package com.promanage.github;

import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Applies the GitHub retention rules: payloads are dropped after 90 days (only for deliveries
 * that already finished routing), feed documents after 90 days, and dedupe rows after 400 days.
 */
@Service
public class GithubRetentionService {

    public record Result(int payloadsPurged, long eventsDeleted, int deliveriesDeleted) {}

    private static final Logger log = LoggerFactory.getLogger(GithubRetentionService.class);

    private final GithubDeliveryRepository deliveryRepository;
    private final GithubActivityRepository activityRepository;
    private final AppProperties properties;
    private final Clock clock;

    public GithubRetentionService(
        GithubDeliveryRepository deliveryRepository,
        GithubActivityRepository activityRepository,
        AppProperties properties,
        Clock clock
    ) {
        this.deliveryRepository = deliveryRepository;
        this.activityRepository = activityRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public Result purge() {
        AppProperties.Github github = properties.getGithub();
        return purge(github.getPayloadRetention(), github.getEventRetention(), github.getDedupeRetention());
    }

    public Result purge(Duration payloadRetention, Duration eventRetention, Duration dedupeRetention) {
        Instant now = Instant.now(clock);
        int payloads = deliveryRepository.purgePayloads(now.minus(payloadRetention));
        long events = activityRepository.deleteOlderThan(now.minus(eventRetention));
        int deliveries = deliveryRepository.deleteDeliveriesReceivedBefore(now.minus(dedupeRetention));
        Result result = new Result(payloads, events, deliveries);
        if (payloads > 0 || events > 0 || deliveries > 0) {
            log.info(
                "GitHub retention purged payloads={} events={} deliveries={}",
                payloads,
                events,
                deliveries
            );
        }
        return result;
    }
}
