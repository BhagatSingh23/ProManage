package com.promanage.github;

import com.promanage.chat.ChatCacheService;
import com.promanage.chat.ChatDtos.ChatMessageResponse;
import com.promanage.chat.ChatGithubMetadata;
import com.promanage.chat.ChatMemberEntity;
import com.promanage.chat.ChatMemberRepository;
import com.promanage.chat.ChatMessageDocument;
import com.promanage.chat.ChatRealtimePublisher;
import com.promanage.chat.ChatRoomEntity;
import com.promanage.chat.RoomSequenceGenerator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Writes the activity-feed document and the idempotent {@code GITHUB} chat message for one
 * delivery and team. Re-running with the same delivery never creates a second message: the
 * message id is derived from (deliveryId, teamId) and the sequence is allocated only on insert.
 */
@Service
public class GithubTeamDeliveryChatService {

    private final MongoTemplate mongoTemplate;
    private final RoomSequenceGenerator sequenceGenerator;
    private final ChatRealtimePublisher realtimePublisher;
    private final ChatCacheService cacheService;
    private final ChatMemberRepository chatMemberRepository;
    private final GithubActivityService activityService;
    private final Clock clock;

    public GithubTeamDeliveryChatService(
        MongoTemplate mongoTemplate,
        RoomSequenceGenerator sequenceGenerator,
        ChatRealtimePublisher realtimePublisher,
        ChatCacheService cacheService,
        ChatMemberRepository chatMemberRepository,
        GithubActivityService activityService,
        Clock clock
    ) {
        this.mongoTemplate = mongoTemplate;
        this.sequenceGenerator = sequenceGenerator;
        this.realtimePublisher = realtimePublisher;
        this.cacheService = cacheService;
        this.chatMemberRepository = chatMemberRepository;
        this.activityService = activityService;
        this.clock = clock;
    }

    public UUID deliver(
        GithubDeliveryRepository.DeliveryRow delivery,
        GithubRepositoryEntity repository,
        UUID teamId,
        ChatRoomEntity room,
        NormalizedGithubEvent event
    ) {
        GithubActivityService.Actor actor = activityService
            .resolveActor(delivery.projectId(), event.actorLogin())
            .orElse(null);
        String actorName = actor != null
            ? actor.displayName()
            : (event.actorLogin() == null ? "GitHub" : event.actorLogin());

        activityService.store(GithubActivityEventFactory.create(
            delivery,
            repository,
            teamId,
            event,
            "DELIVERED",
            actor == null ? null : actor.employeeId(),
            actorName
        ));

        UUID messageId = messageId(delivery.deliveryId(), teamId);
        ChatMessageDocument existing = mongoTemplate.findOne(
            Query.query(Criteria.where("messageId").is(messageId.toString())),
            ChatMessageDocument.class
        );
        if (existing != null) {
            return messageId;
        }

        Map<String, Object> github = new LinkedHashMap<>();
        github.put("repoFullName", event.repoFullName());
        github.put("eventName", event.eventName());
        github.put("branch", event.branch());
        github.put("tag", event.tag());
        github.put("prNumber", event.prNumber());
        github.put("prTitle", event.prTitle());
        github.put("url", event.url());
        github.put("actorLogin", event.actorLogin());
        github.put("actorEmployeeId", actor == null ? null : actor.employeeId().toString());
        github.put("actorName", actorName);
        github.put("occurredAt", event.occurredAt());
        github.put("deliveryId", delivery.deliveryId());

        ChatMessageDocument doc = new ChatMessageDocument();
        doc.setMessageId(messageId.toString());
        doc.setRoomId(room.getId().toString());
        doc.setSeq(sequenceGenerator.nextSeq(room.getId()));
        doc.setSenderType("GITHUB");
        doc.setSenderUserId(null);
        doc.setSenderSnapshotName(actorName);
        doc.setBody(event.summary());
        doc.setGithub(github);
        doc.setCreatedAt(Instant.now(clock));

        ChatMessageDocument saved;
        try {
            saved = mongoTemplate.insert(doc);
        } catch (DuplicateKeyException dup) {
            ChatMessageDocument winner = mongoTemplate.findOne(
                Query.query(Criteria.where("messageId").is(messageId.toString())),
                ChatMessageDocument.class
            );
            if (winner != null) {
                return messageId;
            }
            throw dup;
        }

        List<ChatMemberEntity> members = chatMemberRepository.findAllByRoomId(room.getId());
        cacheService.invalidateUnreadForUsers(
            room.getId(),
            members.stream().map(ChatMemberEntity::getUserId).toList()
        );

        ChatGithubMetadata metadata = new ChatGithubMetadata(
            event.repoFullName(),
            event.eventName(),
            event.branch(),
            event.tag(),
            event.prNumber(),
            event.prTitle(),
            event.url(),
            event.actorLogin(),
            actor == null ? null : actor.employeeId(),
            actorName,
            event.occurredAt(),
            delivery.deliveryId()
        );
        realtimePublisher.publishRoomEnvelope(
            room.getId(),
            "message.new",
            new ChatMessageResponse(
                saved.getMessageId(),
                null,
                room.getId(),
                saved.getSeq(),
                "GITHUB",
                null,
                actorName,
                actorName,
                null,
                saved.getBody(),
                null,
                metadata,
                saved.getCreatedAt()
            )
        );
        return messageId;
    }

    static UUID messageId(String deliveryId, UUID teamId) {
        return UUID.nameUUIDFromBytes(
            ("github:" + deliveryId + ":" + teamId).getBytes(StandardCharsets.UTF_8)
        );
    }
}
