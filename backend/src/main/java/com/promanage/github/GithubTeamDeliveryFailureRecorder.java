package com.promanage.github;

import com.promanage.config.AppProperties;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists a failed team-delivery attempt in its own transaction. The outbox executor rolls
 * back the handler transaction on failure, so the attempt counter must commit separately or
 * it would be lost and the status would stay {@code PENDING}.
 */
@Service
public class GithubTeamDeliveryFailureRecorder {

    private final GithubDeliveryRepository deliveryRepository;
    private final AppProperties properties;

    public GithubTeamDeliveryFailureRecorder(
        GithubDeliveryRepository deliveryRepository,
        AppProperties properties
    ) {
        this.deliveryRepository = deliveryRepository;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int record(UUID deliveryRowId, UUID teamId, String error) {
        return deliveryRepository.markTeamFailed(
            deliveryRowId,
            teamId,
            error,
            properties.getOutbox().getMaxAttempts()
        );
    }
}
