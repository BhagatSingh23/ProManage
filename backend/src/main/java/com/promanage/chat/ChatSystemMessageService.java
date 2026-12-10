package com.promanage.chat;

import com.promanage.chat.ChatDtos.ChatMessageResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Persists deterministic {@code SYSTEM} chat messages idempotently into MongoDB {@code messages}.
 */
@Service
public class ChatSystemMessageService {

    private final MongoTemplate mongoTemplate;
    private final RoomSequenceGenerator sequenceGenerator;
    private final ChatRealtimePublisher realtimePublisher;
    private final Clock clock;

    public ChatSystemMessageService(
        MongoTemplate mongoTemplate,
        RoomSequenceGenerator sequenceGenerator,
        ChatRealtimePublisher realtimePublisher,
        Clock clock
    ) {
        this.mongoTemplate = mongoTemplate;
        this.sequenceGenerator = sequenceGenerator;
        this.realtimePublisher = realtimePublisher;
        this.clock = clock;
    }

    public ChatMessageDocument persistSystemMessageIdempotently(
        UUID messageId,
        UUID roomId,
        String systemEventType,
        String body
    ) {
        String messageIdStr = messageId.toString();
        ChatMessageDocument existing = mongoTemplate.findOne(
            Query.query(Criteria.where("messageId").is(messageIdStr)),
            ChatMessageDocument.class
        );
        if (existing != null) {
            return existing;
        }

        ChatMessageDocument doc = new ChatMessageDocument();
        doc.setMessageId(messageIdStr);
        doc.setRoomId(roomId.toString());
        doc.setSeq(sequenceGenerator.nextSeq(roomId));
        doc.setSenderType("SYSTEM");
        doc.setSenderUserId(null);
        doc.setSenderSnapshotName("System");
        doc.setSystemEventType(systemEventType);
        doc.setBody(body);
        doc.setCreatedAt(Instant.now(clock));

        try {
            ChatMessageDocument saved = mongoTemplate.insert(doc);
            realtimePublisher.publishRoomEnvelope(
                roomId,
                "message.new",
                new ChatMessageResponse(
                    saved.getMessageId(),
                    null,
                    roomId,
                    saved.getSeq(),
                    "SYSTEM",
                    null,
                    "System",
                    "System",
                    saved.getSystemEventType(),
                    saved.getBody(),
                    null,
                    null,
                    saved.getCreatedAt()
                )
            );
            return saved;
        } catch (DuplicateKeyException dup) {
            ChatMessageDocument winner = mongoTemplate.findOne(
                Query.query(Criteria.where("messageId").is(messageIdStr)),
                ChatMessageDocument.class
            );
            if (winner != null) {
                return winner;
            }
            throw dup;
        }
    }
}
