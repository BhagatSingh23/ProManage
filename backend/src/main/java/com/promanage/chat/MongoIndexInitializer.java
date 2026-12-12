package com.promanage.chat;

import java.time.Clock;
import java.time.Instant;
import org.bson.BsonType;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.index.TextIndexDefinition;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

/**
 * Versioned MongoDB index initializer tracked in {@code _mongo_migrations}. Each migration is
 * applied on its own, so a database that already ran 001 still gets 002.
 */
@Component
public class MongoIndexInitializer implements ApplicationRunner {

    public static final String MIGRATION_001 = "001_chat_indexes";
    public static final String MIGRATION_002 = "002_github_indexes";
    public static final String MIGRATION_003 = "003_chat_search_indexes";
    private static final String MIGRATIONS_COLLECTION = "_mongo_migrations";
    private static final Logger log = LoggerFactory.getLogger(MongoIndexInitializer.class);

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    public MongoIndexInitializer(MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        ensureIndexes();
    }

    public void ensureIndexes() {
        if (!applied(MIGRATION_001)) {
            applyChatIndexes();
            markApplied(MIGRATION_001, "Phase 3 chat messages and read_cursors indexes");
        }
        if (!applied(MIGRATION_002)) {
            applyGithubIndexes();
            markApplied(MIGRATION_002, "Phase 4 GitHub activity feed indexes");
        }
        if (!applied(MIGRATION_003)) {
            applyChatSearchAndAttachmentIndexes();
            markApplied(MIGRATION_003, "Phase 3d chat search text index and pending_attachments indexes");
        }
    }

    private boolean applied(String migration) {
        return mongoTemplate.findById(migration, Document.class, MIGRATIONS_COLLECTION) != null;
    }

    private void markApplied(String migration, String description) {
        Document migrationDoc = new Document("_id", migration)
            .append("description", description)
            .append("appliedAt", Instant.now(clock));
        try {
            mongoTemplate.insert(migrationDoc, MIGRATIONS_COLLECTION);
            log.info("Applied MongoDB migration {}", migration);
        } catch (DuplicateKeyException ignored) {
            // Another instance applied concurrently
        }
    }

    private void applyChatIndexes() {
        IndexOperations msgOps = mongoTemplate.indexOps("messages");
        msgOps.ensureIndex(
            new Index()
                .on("roomId", Sort.Direction.ASC)
                .on("seq", Sort.Direction.DESC)
                .unique()
                .named("idx_messages_room_seq")
        );
        msgOps.ensureIndex(
            new Index()
                .on("messageId", Sort.Direction.ASC)
                .unique()
                .named("uq_messages_message_id")
        );
        msgOps.ensureIndex(
            new Index()
                .on("roomId", Sort.Direction.ASC)
                .on("senderUserId", Sort.Direction.ASC)
                .on("clientMessageId", Sort.Direction.ASC)
                .unique()
                .named("uq_messages_client_msg_id")
                .partial(PartialIndexFilter.of(Criteria.where("clientMessageId").type(BsonType.STRING.getValue())))
        );
        msgOps.ensureIndex(
            new Index()
                .on("roomId", Sort.Direction.ASC)
                .on("createdAt", Sort.Direction.DESC)
                .named("idx_messages_room_created_at")
        );

        IndexOperations cursorOps = mongoTemplate.indexOps("read_cursors");
        cursorOps.ensureIndex(
            new Index()
                .on("roomId", Sort.Direction.ASC)
                .on("userId", Sort.Direction.ASC)
                .unique()
                .named("uq_read_cursors_room_user")
        );
        cursorOps.ensureIndex(
            new Index()
                .on("userId", Sort.Direction.ASC)
                .named("idx_read_cursors_user_id")
        );
    }

    private void applyChatSearchAndAttachmentIndexes() {
        IndexOperations msgOps = mongoTemplate.indexOps("messages");
        msgOps.ensureIndex(
            TextIndexDefinition.builder()
                .onField("body")
                .named("idx_messages_body_text")
                .build()
        );
        msgOps.ensureIndex(
            new Index()
                .on("roomId", Sort.Direction.ASC)
                .on("deletedAt", Sort.Direction.ASC)
                .on("seq", Sort.Direction.DESC)
                .named("idx_messages_room_deleted_seq")
        );

        IndexOperations pendingOps = mongoTemplate.indexOps("pending_attachments");
        pendingOps.ensureIndex(
            new Index()
                .on("attachmentId", Sort.Direction.ASC)
                .unique()
                .named("uq_pending_attachment_id")
        );
        pendingOps.ensureIndex(
            new Index()
                .on("expiresAt", Sort.Direction.ASC)
                .named("idx_pending_attachments_expires")
        );
    }

    private void applyGithubIndexes() {
        IndexOperations activityOps = mongoTemplate.indexOps("github_activity_events");
        activityOps.ensureIndex(
            new Index()
                .on("eventId", Sort.Direction.ASC)
                .unique()
                .named("uq_github_activity_event_id")
        );
        activityOps.ensureIndex(
            new Index()
                .on("projectId", Sort.Direction.ASC)
                .on("teamId", Sort.Direction.ASC)
                .on("occurredAt", Sort.Direction.DESC)
                .on("eventId", Sort.Direction.DESC)
                .named("idx_github_activity_project_team_occurred")
        );
        activityOps.ensureIndex(
            new Index()
                .on("projectId", Sort.Direction.ASC)
                .on("actorLogin", Sort.Direction.ASC)
                .named("idx_github_activity_project_actor")
        );
        activityOps.ensureIndex(
            new Index()
                .on("deliveryId", Sort.Direction.ASC)
                .on("teamId", Sort.Direction.ASC)
                .named("idx_github_activity_delivery_team")
        );
        activityOps.ensureIndex(
            new Index()
                .on("receivedAt", Sort.Direction.ASC)
                .named("idx_github_activity_received_at")
        );
    }
}
