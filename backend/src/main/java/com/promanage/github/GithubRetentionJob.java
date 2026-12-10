package com.promanage.github;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class GithubRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(GithubRetentionJob.class);

    private final GithubRetentionService retentionService;

    public GithubRetentionJob(GithubRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(
        fixedDelayString = "${app.github.retention-cleanup-interval:1h}",
        initialDelayString = "${app.github.retention-cleanup-initial-delay:5m}"
    )
    public void run() {
        try {
            retentionService.purge();
        } catch (RuntimeException ex) {
            log.error("GitHub retention cleanup failed", ex);
        }
    }
}
