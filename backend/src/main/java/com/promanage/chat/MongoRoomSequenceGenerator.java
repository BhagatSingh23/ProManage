package com.promanage.chat;

import java.util.UUID;
import org.bson.Document;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/**
 * Atomic per-room monotonic sequence generator backed by Mongo {@code room_counters}.
 */
@Component
public class MongoRoomSequenceGenerator implements RoomSequenceGenerator {

    private static final String COLLECTION = "room_counters";

    private final MongoTemplate mongoTemplate;

    public MongoRoomSequenceGenerator(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    public long nextSeq(UUID roomId) {
        Document counter = mongoTemplate.findAndModify(
            Query.query(Criteria.where("_id").is(roomId.toString())),
            new Update().inc("seq", 1L),
            FindAndModifyOptions.options().upsert(true).returnNew(true),
            Document.class,
            COLLECTION
        );
        if (counter == null || counter.get("seq") == null) {
            throw new IllegalStateException("Failed to allocate sequence for roomId=" + roomId);
        }
        return ((Number) counter.get("seq")).longValue();
    }
}
