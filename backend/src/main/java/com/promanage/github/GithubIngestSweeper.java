package com.promanage.github;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class GithubIngestSweeper {

    private static final Logger log = LoggerFactory.getLogger(GithubIngestSweeper.class);

    private final GithubIngestRecoveryService recoveryService;

    public GithubIngestSweeper(GithubIngestRecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @Scheduled(fixedDelayString = "${app.github.ingest-sweep-interval}")
    public void scheduledSweep() {
        try {
            int requeued = recoveryService.requeueStuckDeliveries();
            if (requeued > 0) {
                log.warn("Re-enqueued {} GitHub deliveries that had no outbox row", requeued);
            }
        } catch (Exception ex) {
            log.error("GitHub ingest recovery sweep failed", ex);
        }
    }
}
