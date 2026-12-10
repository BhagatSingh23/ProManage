package com.promanage.github;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

@Repository
public class GithubActivityRepository {

    public record FeedCursor(Instant occurredAt, String eventId) {}

    private final MongoTemplate mongoTemplate;

    public GithubActivityRepository(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /** Idempotent insert: the deterministic event id is the natural key. */
    public void insertIfAbsent(GithubActivityEventDocument document) {
        try {
            mongoTemplate.insert(document);
        } catch (DuplicateKeyException ignored) {
            // Already stored by a retry
        }
    }

    public List<GithubActivityEventDocument> feed(
        UUID projectId,
        Collection<UUID> teamIds,
        boolean unassignedOnly,
        UUID repositoryId,
        String eventName,
        String actorLogin,
        FeedCursor before,
        int limit
    ) {
        Criteria criteria = Criteria.where("projectId").is(projectId.toString());
        if (unassignedOnly) {
            criteria = criteria.and("teamId").is(null);
        } else if (teamIds != null) {
            criteria = criteria.and("teamId").in(teamIds.stream().map(UUID::toString).toList());
        }
        if (repositoryId != null) {
            criteria = criteria.and("repositoryId").is(repositoryId.toString());
        }
        if (eventName != null) {
            criteria = criteria.and("eventName").is(eventName);
        }
        if (actorLogin != null) {
            criteria = criteria.and("actorLogin").is(actorLogin);
        }
        if (before != null) {
            criteria = criteria.orOperator(
                Criteria.where("occurredAt").lt(before.occurredAt()),
                Criteria.where("occurredAt").is(before.occurredAt()).and("eventId").lt(before.eventId())
            );
        }

        Query query = Query.query(criteria)
            .with(Sort.by(Sort.Direction.DESC, "occurredAt").and(Sort.by(Sort.Direction.DESC, "eventId")))
            .limit(limit + 1);
        if (actorLogin != null) {
            query.collation(org.springframework.data.mongodb.core.query.Collation.of("en").strength(2));
        }
        return mongoTemplate.find(query, GithubActivityEventDocument.class);
    }

    public long deleteOlderThan(Instant cutoff) {
        return mongoTemplate.remove(
            Query.query(Criteria.where("receivedAt").lt(cutoff)),
            GithubActivityEventDocument.class
        ).getDeletedCount();
    }
}
