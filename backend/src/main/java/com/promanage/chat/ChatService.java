package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.ChatDtos.ChatMemberResponse;
import com.promanage.chat.ChatDtos.ChatMessagePageResponse;
import com.promanage.chat.ChatDtos.ChatMessageResponse;
import com.promanage.chat.ChatDtos.ChatReplyPreviewResponse;
import com.promanage.chat.ChatDtos.ChatRoomDetailResponse;
import com.promanage.chat.ChatDtos.ChatRoomSummaryResponse;
import com.promanage.chat.ChatDtos.ReadCursorResponse;
import com.promanage.chat.ChatDtos.SendMessageRequest;
import com.promanage.chat.ChatDtos.UpdateReadCursorRequest;
import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class ChatService {

    public record SendMessageResult(boolean duplicate, ChatMessageResponse message) {}

    private final ChatRoomRepository chatRoomRepository;
    private final ChatMemberRepository chatMemberRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final RoomSequenceGenerator sequenceGenerator;
    private final ChatCacheService cacheService;
    private final RedisChatRateLimiter rateLimiter;
    private final ChatRealtimePublisher realtimePublisher;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final AppProperties properties;
    private final Clock clock;

    public ChatService(
        ChatRoomRepository chatRoomRepository,
        ChatMemberRepository chatMemberRepository,
        UserRepository userRepository,
        MongoTemplate mongoTemplate,
        RoomSequenceGenerator sequenceGenerator,
        ChatCacheService cacheService,
        RedisChatRateLimiter rateLimiter,
        ChatRealtimePublisher realtimePublisher,
        NamedParameterJdbcTemplate namedJdbcTemplate,
        AppProperties properties,
        Clock clock
    ) {
        this.chatRoomRepository = chatRoomRepository;
        this.chatMemberRepository = chatMemberRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.sequenceGenerator = sequenceGenerator;
        this.cacheService = cacheService;
        this.rateLimiter = rateLimiter;
        this.realtimePublisher = realtimePublisher;
        this.namedJdbcTemplate = namedJdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    public List<ChatRoomSummaryResponse> listMyRooms(AuthenticatedUser actor) {
        List<ChatMemberEntity> memberships = chatMemberRepository.findAllByUserId(actor.userId());
        if (memberships.isEmpty()) {
            return List.of();
        }
        List<UUID> roomIds = memberships.stream()
            .map(ChatMemberEntity::getRoomId)
            .distinct()
            .toList();

        List<ChatRoomEntity> rooms = new ArrayList<>(chatRoomRepository.findAllById(roomIds));
        rooms.sort(
            Comparator.comparing((ChatRoomEntity r) -> r.getRoomType() == ChatRoomType.LEADERSHIP ? 0 : 1)
                .thenComparing(ChatRoomEntity::getName, String.CASE_INSENSITIVE_ORDER)
        );
        if (rooms.isEmpty()) {
            return List.of();
        }

        List<UUID> orderedRoomIds = rooms.stream().map(ChatRoomEntity::getId).toList();
        List<String> orderedRoomIdStrings = orderedRoomIds.stream().map(UUID::toString).toList();

        Map<UUID, Integer> memberCounts = loadMemberCounts(orderedRoomIds);
        Map<String, ChatMessageDocument> latestDocs = loadLatestMessagePerRoom(orderedRoomIdStrings);
        Map<String, Long> latestSeqByRoom = loadRoomCounterSeqs(orderedRoomIdStrings, latestDocs);
        Map<String, ReadCursorDocument> cursorsByRoom = loadUserCursors(actor.userId(), orderedRoomIdStrings);

        Map<UUID, Long> cachedUnreads = cacheService.getCachedUnreadCounts(actor.userId(), orderedRoomIds);
        Map<UUID, Long> computedMisses = new HashMap<>();
        for (UUID roomId : orderedRoomIds) {
            if (!cachedUnreads.containsKey(roomId)) {
                long latestSeq = latestSeqByRoom.getOrDefault(roomId.toString(), 0L);
                ReadCursorDocument cursor = cursorsByRoom.get(roomId.toString());
                long lastReadSeq = cursor == null ? 0L : cursor.getLastReadSeq();
                long unread = computeUnreadCount(roomId, actor.userId(), lastReadSeq, latestSeq);
                computedMisses.put(roomId, unread);
                cachedUnreads.put(roomId, unread);
            }
        }
        cacheService.cacheUnreadCounts(actor.userId(), computedMisses);

        List<ChatMessageDocument> docsToHydrate = orderedRoomIds.stream()
            .map(id -> latestDocs.get(id.toString()))
            .filter(d -> d != null)
            .toList();
        Map<String, ChatMessageResponse> hydratedByMsgId = hydrateMessages(docsToHydrate)
            .stream()
            .collect(Collectors.toMap(ChatMessageResponse::messageId, Function.identity()));

        List<ChatRoomSummaryResponse> out = new ArrayList<>(rooms.size());
        for (ChatRoomEntity room : rooms) {
            String ridStr = room.getId().toString();
            ChatMessageDocument latestDoc = latestDocs.get(ridStr);
            ChatMessageResponse lastMsg = latestDoc == null ? null : hydratedByMsgId.get(latestDoc.getMessageId());
            long latestSeq = latestSeqByRoom.getOrDefault(ridStr, 0L);
            ReadCursorDocument cursor = cursorsByRoom.get(ridStr);
            long lastReadSeq = cursor == null ? 0L : cursor.getLastReadSeq();
            long unreadCount = cachedUnreads.getOrDefault(room.getId(), 0L);

            out.add(new ChatRoomSummaryResponse(
                room.getId(),
                room.getProjectId(),
                room.getTeamId(),
                room.getRoomType(),
                room.getName(),
                room.getStatus(),
                memberCounts.getOrDefault(room.getId(), 0),
                latestSeq,
                lastReadSeq,
                unreadCount,
                lastMsg,
                room.getUpdatedAt()
            ));
        }
        return out;
    }

    public ChatRoomDetailResponse getRoomDetail(AuthenticatedUser actor, UUID roomId) {
        ChatRoomEntity room = requireMemberAndRoom(actor.userId(), roomId);
        List<ChatMemberResponse> members = loadRoomMembers(roomId);

        long latestSeq = loadSingleRoomLatestSeq(roomId);
        ReadCursorDocument cursor = findCursor(roomId, actor.userId());
        long lastReadSeq = cursor == null ? 0L : cursor.getLastReadSeq();
        long unreadCount = resolveUnreadWithCache(roomId, actor.userId(), lastReadSeq, latestSeq);

        return new ChatRoomDetailResponse(
            room.getId(),
            room.getProjectId(),
            room.getTeamId(),
            room.getRoomType(),
            room.getName(),
            room.getStatus(),
            latestSeq,
            lastReadSeq,
            unreadCount,
            members,
            room.getCreatedAt(),
            room.getUpdatedAt()
        );
    }

    public ChatMessagePageResponse listMessages(
        AuthenticatedUser actor,
        UUID roomId,
        Long beforeSeq,
        Long afterSeq,
        Integer limitParam
    ) {
        if (beforeSeq != null && afterSeq != null) {
            throw ApiException.badRequest(
                "conflicting-pagination-cursors",
                "Bad Request",
                "Specify at most one of beforeSeq or afterSeq."
            );
        }
        int limit = limitParam == null ? properties.getChat().getDefaultPageSize() : limitParam;
        int maxPageSize = properties.getChat().getMaxPageSize();
        if (limit < 1 || limit > maxPageSize) {
            throw ApiException.badRequest(
                "invalid-page-limit",
                "Bad Request",
                "limit must be between 1 and " + maxPageSize + "."
            );
        }

        requireMemberAndRoom(actor.userId(), roomId);
        String roomIdStr = roomId.toString();

        Criteria criteria = Criteria.where("roomId").is(roomIdStr);
        boolean forward = afterSeq != null;
        if (forward) {
            criteria = criteria.and("seq").gt(afterSeq);
        } else if (beforeSeq != null) {
            criteria = criteria.and("seq").lt(beforeSeq);
        }

        Query query = Query.query(criteria)
            .with(Sort.by(forward ? Sort.Direction.ASC : Sort.Direction.DESC, "seq"))
            .limit(limit + 1);

        List<ChatMessageDocument> fetched = mongoTemplate.find(query, ChatMessageDocument.class);
        boolean hasMore = fetched.size() > limit;
        List<ChatMessageDocument> pageDocs = hasMore ? new ArrayList<>(fetched.subList(0, limit)) : new ArrayList<>(fetched);

        if (!forward) {
            Collections.reverse(pageDocs);
        }

        List<ChatMessageResponse> items = hydrateMessages(pageDocs);
        long latestSeq = loadSingleRoomLatestSeq(roomId);
        Long oldestSeq = items.isEmpty() ? null : items.getFirst().seq();
        Long newestSeq = items.isEmpty() ? null : items.getLast().seq();

        return new ChatMessagePageResponse(roomId, items, latestSeq, oldestSeq, newestSeq, hasMore);
    }

    public SendMessageResult sendMessage(AuthenticatedUser actor, UUID roomId, SendMessageRequest req) {
        ChatRoomEntity room = requireMemberAndRoom(actor.userId(), roomId);
        if (room.getStatus() == ChatRoomStatus.READ_ONLY) {
            throw ApiException.conflict(
                "room-read-only",
                "Conflict",
                "Cannot send messages to an archived team's read-only chat."
            );
        }

        String trimmedBody = req.body() == null ? "" : req.body().trim();
        int maxLen = properties.getChat().getMaxMessageBodyLength();
        if (!StringUtils.hasText(trimmedBody)) {
            throw ApiException.badRequest("empty-message-body", "Bad Request", "Message body cannot be blank.");
        }
        if (trimmedBody.length() > maxLen) {
            throw ApiException.badRequest(
                "message-body-too-long",
                "Bad Request",
                "Message body exceeds maximum length of " + maxLen + " characters."
            );
        }

        String roomIdStr = roomId.toString();
        String userIdStr = actor.userId().toString();
        String clientMsgIdStr = req.clientMessageId() == null ? null : req.clientMessageId().toString();

        if (clientMsgIdStr != null) {
            ChatMessageDocument existing = findByClientMessageId(roomIdStr, userIdStr, clientMsgIdStr);
            if (existing != null) {
                return new SendMessageResult(true, hydrateMessages(List.of(existing)).getFirst());
            }
        }

        rateLimiter.checkAndConsume(actor.userId());

        String replyToStr = null;
        if (req.replyToMessageId() != null) {
            replyToStr = req.replyToMessageId().toString();
            ChatMessageDocument replyTarget = mongoTemplate.findOne(
                Query.query(Criteria.where("roomId").is(roomIdStr).and("messageId").is(replyToStr)),
                ChatMessageDocument.class
            );
            if (replyTarget == null) {
                throw ApiException.badRequest(
                    "invalid-reply-target",
                    "Bad Request",
                    "Referenced reply message does not exist in this chat room."
                );
            }
        }

        UserEntity sender = userRepository.findById(actor.userId())
            .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Unauthorized", "Caller not found."));

        ChatMessageDocument doc = new ChatMessageDocument();
        doc.setMessageId(UUID.randomUUID().toString());
        doc.setClientMessageId(clientMsgIdStr);
        doc.setRoomId(roomIdStr);
        doc.setSeq(sequenceGenerator.nextSeq(roomId));
        doc.setSenderType("USER");
        doc.setSenderUserId(userIdStr);
        doc.setSenderSnapshotName(sender.getFullName());
        doc.setSystemEventType(null);
        doc.setBody(trimmedBody);
        doc.setReplyToMessageId(replyToStr);
        doc.setCreatedAt(Instant.now(clock));

        ChatMessageDocument saved;
        try {
            saved = mongoTemplate.insert(doc);
        } catch (DuplicateKeyException dup) {
            if (clientMsgIdStr != null) {
                ChatMessageDocument winner = findByClientMessageId(roomIdStr, userIdStr, clientMsgIdStr);
                if (winner != null) {
                    return new SendMessageResult(true, hydrateMessages(List.of(winner)).getFirst());
                }
            }
            throw dup;
        }

        List<UUID> otherMemberIds = chatMemberRepository.findAllByRoomId(roomId).stream()
            .map(ChatMemberEntity::getUserId)
            .filter(uid -> !uid.equals(actor.userId()))
            .toList();
        cacheService.invalidateUnreadForUsers(roomId, otherMemberIds);

        ChatMessageResponse response = hydrateMessages(List.of(saved)).getFirst();
        realtimePublisher.publishRoomEnvelope(roomId, "message.new", response);
        return new SendMessageResult(false, response);
    }

    public ReadCursorResponse updateReadCursor(
        AuthenticatedUser actor,
        UUID roomId,
        UpdateReadCursorRequest req
    ) {
        requireMemberAndRoom(actor.userId(), roomId);

        String roomIdStr = roomId.toString();
        String userIdStr = actor.userId().toString();
        String targetMessageIdStr = req.lastReadMessageId().toString();

        ChatMessageDocument targetMsg = mongoTemplate.findOne(
            Query.query(Criteria.where("roomId").is(roomIdStr).and("messageId").is(targetMessageIdStr)),
            ChatMessageDocument.class
        );
        if (targetMsg == null) {
            throw ApiException.notFound(
                "message-not-found",
                "Not Found",
                "Message not found in this chat room."
            );
        }

        Instant now = Instant.now(clock);
        ReadCursorDocument finalCursor = advanceCursorMonotonically(
            roomIdStr,
            userIdStr,
            targetMsg.getMessageId(),
            targetMsg.getSeq(),
            now
        );

        long latestSeq = loadSingleRoomLatestSeq(roomId);
        long unreadCount = computeUnreadCount(roomId, actor.userId(), finalCursor.getLastReadSeq(), latestSeq);
        cacheService.cacheSingleUnreadCount(actor.userId(), roomId, unreadCount);

        realtimePublisher.publishRoomEnvelope(
            roomId,
            "read.receipt",
            Map.of(
                "roomId", roomIdStr,
                "userId", userIdStr,
                "lastReadMessageId", finalCursor.getLastReadMessageId(),
                "lastReadSeq", finalCursor.getLastReadSeq(),
                "updatedAt", finalCursor.getUpdatedAt().toString()
            )
        );

        return new ReadCursorResponse(
            roomId,
            finalCursor.getLastReadMessageId(),
            finalCursor.getLastReadSeq(),
            unreadCount,
            finalCursor.getUpdatedAt()
        );
    }

    private ReadCursorDocument advanceCursorMonotonically(
        String roomIdStr,
        String userIdStr,
        String targetMessageId,
        long targetSeq,
        Instant now
    ) {
        for (int attempt = 0; attempt < 2; attempt++) {
            ReadCursorDocument existing = findCursor(roomIdStr, userIdStr);
            if (existing == null) {
                ReadCursorDocument created = new ReadCursorDocument();
                created.setRoomId(roomIdStr);
                created.setUserId(userIdStr);
                created.setLastReadMessageId(targetMessageId);
                created.setLastReadSeq(targetSeq);
                created.setUpdatedAt(now);
                try {
                    return mongoTemplate.insert(created);
                } catch (DuplicateKeyException ignored) {
                    continue;
                }
            }
            if (existing.getLastReadSeq() >= targetSeq) {
                return existing;
            }
            mongoTemplate.updateFirst(
                Query.query(
                    Criteria.where("roomId").is(roomIdStr)
                        .and("userId").is(userIdStr)
                        .and("lastReadSeq").lt(targetSeq)
                ),
                new Update()
                    .set("lastReadMessageId", targetMessageId)
                    .set("lastReadSeq", targetSeq)
                    .set("updatedAt", now),
                ReadCursorDocument.class
            );
            return findCursor(roomIdStr, userIdStr);
        }
        return findCursor(roomIdStr, userIdStr);
    }

    private ChatRoomEntity requireMemberAndRoom(UUID userId, UUID roomId) {
        ChatRoomEntity room = chatRoomRepository.findById(roomId)
            .orElseThrow(() -> ApiException.notFound("chat-room-not-found", "Not Found", "Chat room not found."));
        if (!cacheService.isMember(roomId, userId)) {
            throw ApiException.notFound("chat-room-not-found", "Not Found", "Chat room not found.");
        }
        return room;
    }

    private ChatMessageDocument findByClientMessageId(String roomIdStr, String senderUserIdStr, String clientMsgIdStr) {
        return mongoTemplate.findOne(
            Query.query(
                Criteria.where("roomId").is(roomIdStr)
                    .and("senderUserId").is(senderUserIdStr)
                    .and("clientMessageId").is(clientMsgIdStr)
            ),
            ChatMessageDocument.class
        );
    }

    private long resolveUnreadWithCache(UUID roomId, UUID userId, long lastReadSeq, long latestSeq) {
        Map<UUID, Long> cached = cacheService.getCachedUnreadCounts(userId, List.of(roomId));
        if (cached.containsKey(roomId)) {
            return cached.get(roomId);
        }
        long unread = computeUnreadCount(roomId, userId, lastReadSeq, latestSeq);
        cacheService.cacheSingleUnreadCount(userId, roomId, unread);
        return unread;
    }

    private long computeUnreadCount(UUID roomId, UUID userId, long lastReadSeq, long latestSeq) {
        if (latestSeq <= lastReadSeq) {
            return 0L;
        }
        return mongoTemplate.count(
            Query.query(
                Criteria.where("roomId").is(roomId.toString())
                    .and("seq").gt(lastReadSeq)
                    .and("senderType").in("USER", "GITHUB")
                    .and("senderUserId").ne(userId.toString())
            ),
            ChatMessageDocument.class
        );
    }

    private List<ChatMessageResponse> hydrateMessages(List<ChatMessageDocument> docs) {
        if (docs.isEmpty()) {
            return List.of();
        }
        Set<String> replyIds = new LinkedHashSet<>();
        Set<UUID> userIds = new LinkedHashSet<>();
        String roomIdStr = docs.getFirst().getRoomId();
        boolean singleRoom = true;

        for (ChatMessageDocument d : docs) {
            if (!roomIdStr.equals(d.getRoomId())) {
                singleRoom = false;
            }
            if (d.getSenderUserId() != null) {
                userIds.add(UUID.fromString(d.getSenderUserId()));
            }
            if (StringUtils.hasText(d.getReplyToMessageId())) {
                replyIds.add(d.getReplyToMessageId());
            }
        }

        Map<String, ChatMessageDocument> replyDocsById = new HashMap<>();
        if (!replyIds.isEmpty()) {
            Criteria replyCrit = Criteria.where("messageId").in(replyIds);
            if (singleRoom) {
                replyCrit = Criteria.where("roomId").is(roomIdStr).and("messageId").in(replyIds);
            }
            List<ChatMessageDocument> foundReplies = mongoTemplate.find(Query.query(replyCrit), ChatMessageDocument.class);
            for (ChatMessageDocument rd : foundReplies) {
                replyDocsById.put(rd.getMessageId(), rd);
                if (rd.getSenderUserId() != null) {
                    userIds.add(UUID.fromString(rd.getSenderUserId()));
                }
            }
        }

        Map<UUID, UserEntity> usersById = userIds.isEmpty()
            ? Map.of()
            : userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(UserEntity::getId, Function.identity()));

        List<ChatMessageResponse> out = new ArrayList<>(docs.size());
        for (ChatMessageDocument d : docs) {
            UUID senderUid = d.getSenderUserId() == null ? null : UUID.fromString(d.getSenderUserId());
            String senderName = resolveDisplayName(senderUid, d.getSenderSnapshotName(), usersById);

            ChatReplyPreviewResponse replyPreview = null;
            if (StringUtils.hasText(d.getReplyToMessageId())) {
                ChatMessageDocument rdoc = replyDocsById.get(d.getReplyToMessageId());
                if (rdoc != null) {
                    UUID rUid = rdoc.getSenderUserId() == null ? null : UUID.fromString(rdoc.getSenderUserId());
                    replyPreview = new ChatReplyPreviewResponse(
                        rdoc.getMessageId(),
                        rdoc.getSeq(),
                        rdoc.getSenderType(),
                        rUid,
                        resolveDisplayName(rUid, rdoc.getSenderSnapshotName(), usersById),
                        rdoc.getBody()
                    );
                }
            }

            out.add(new ChatMessageResponse(
                d.getMessageId(),
                d.getClientMessageId(),
                UUID.fromString(d.getRoomId()),
                d.getSeq(),
                d.getSenderType(),
                senderUid,
                senderName,
                d.getSenderSnapshotName(),
                d.getSystemEventType(),
                d.getBody(),
                replyPreview,
                toGithubMetadata(d.getGithub()),
                d.getCreatedAt()
            ));
        }
        return out;
    }

    static ChatGithubMetadata toGithubMetadata(java.util.Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Object prNumber = raw.get("prNumber");
        Object actorEmployeeId = raw.get("actorEmployeeId");
        Object occurredAt = raw.get("occurredAt");
        return new ChatGithubMetadata(
            stringValue(raw.get("repoFullName")),
            stringValue(raw.get("eventName")),
            stringValue(raw.get("branch")),
            stringValue(raw.get("tag")),
            prNumber instanceof Number num ? num.intValue() : null,
            stringValue(raw.get("prTitle")),
            stringValue(raw.get("url")),
            stringValue(raw.get("actorLogin")),
            actorEmployeeId == null ? null : UUID.fromString(actorEmployeeId.toString()),
            stringValue(raw.get("actorName")),
            toInstant(occurredAt),
            stringValue(raw.get("deliveryId"))
        );
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        return Instant.parse(value.toString());
    }

    private static String resolveDisplayName(
        UUID userId,
        String snapshotName,
        Map<UUID, UserEntity> usersById
    ) {
        if (userId != null) {
            UserEntity user = usersById.get(userId);
            if (user != null && StringUtils.hasText(user.getFullName())) {
                return user.getFullName();
            }
        }
        return StringUtils.hasText(snapshotName) ? snapshotName : "System";
    }

    private Map<UUID, Integer> loadMemberCounts(List<UUID> roomIds) {
        if (roomIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> counts = new HashMap<>();
        namedJdbcTemplate.query(
            "SELECT room_id, COUNT(*) AS cnt FROM chat_members WHERE room_id IN (:roomIds) GROUP BY room_id",
            new MapSqlParameterSource("roomIds", roomIds),
            rs -> {
                counts.put(rs.getObject("room_id", UUID.class), rs.getInt("cnt"));
            }
        );
        return counts;
    }

    private List<ChatMemberResponse> loadRoomMembers(UUID roomId) {
        return namedJdbcTemplate.query(
            """
            SELECT m.user_id, u.full_name, u.email, u.global_role, m.joined_at
            FROM chat_members m
            JOIN users u ON u.id = m.user_id
            WHERE m.room_id = :roomId
            ORDER BY u.full_name ASC
            """,
            new MapSqlParameterSource("roomId", roomId),
            (rs, rowNum) -> new ChatMemberResponse(
                rs.getObject("user_id", UUID.class),
                rs.getString("full_name"),
                rs.getString("email"),
                GlobalRole.valueOf(rs.getString("global_role")),
                rs.getTimestamp("joined_at").toInstant()
            )
        );
    }

    private Map<String, ChatMessageDocument> loadLatestMessagePerRoom(List<String> roomIds) {
        if (roomIds.isEmpty()) {
            return Map.of();
        }
        Aggregation agg = Aggregation.newAggregation(
            Aggregation.match(Criteria.where("roomId").in(roomIds)),
            Aggregation.sort(Sort.by(Sort.Direction.ASC, "roomId").and(Sort.by(Sort.Direction.DESC, "seq"))),
            Aggregation.group("roomId").first(Aggregation.ROOT).as("doc"),
            Aggregation.replaceRoot("doc")
        );
        AggregationResults<ChatMessageDocument> results = mongoTemplate.aggregate(
            agg,
            "messages",
            ChatMessageDocument.class
        );
        Map<String, ChatMessageDocument> map = new HashMap<>();
        for (ChatMessageDocument doc : results.getMappedResults()) {
            map.put(doc.getRoomId(), doc);
        }
        return map;
    }

    private Map<String, Long> loadRoomCounterSeqs(
        List<String> roomIds,
        Map<String, ChatMessageDocument> latestDocs
    ) {
        Map<String, Long> out = new HashMap<>();
        if (roomIds.isEmpty()) {
            return out;
        }
        List<Document> counters = mongoTemplate.find(
            Query.query(Criteria.where("_id").in(roomIds)),
            Document.class,
            "room_counters"
        );
        for (Document doc : counters) {
            Object seqVal = doc.get("seq");
            if (seqVal instanceof Number num) {
                out.put(doc.getString("_id"), num.longValue());
            }
        }
        latestDocs.forEach((rid, msg) -> out.putIfAbsent(rid, msg.getSeq()));
        return out;
    }

    private long loadSingleRoomLatestSeq(UUID roomId) {
        String roomIdStr = roomId.toString();
        Document counter = mongoTemplate.findById(roomIdStr, Document.class, "room_counters");
        if (counter != null && counter.get("seq") instanceof Number num) {
            return num.longValue();
        }
        ChatMessageDocument latest = mongoTemplate.findOne(
            Query.query(Criteria.where("roomId").is(roomIdStr)).with(Sort.by(Sort.Direction.DESC, "seq")),
            ChatMessageDocument.class
        );
        return latest == null ? 0L : latest.getSeq();
    }

    private Map<String, ReadCursorDocument> loadUserCursors(UUID userId, List<String> roomIds) {
        if (roomIds.isEmpty()) {
            return Map.of();
        }
        List<ReadCursorDocument> cursors = mongoTemplate.find(
            Query.query(Criteria.where("userId").is(userId.toString()).and("roomId").in(roomIds)),
            ReadCursorDocument.class
        );
        return cursors.stream().collect(Collectors.toMap(ReadCursorDocument::getRoomId, Function.identity()));
    }

    private ReadCursorDocument findCursor(UUID roomId, UUID userId) {
        return findCursor(roomId.toString(), userId.toString());
    }

    private ReadCursorDocument findCursor(String roomIdStr, String userIdStr) {
        return mongoTemplate.findOne(
            Query.query(Criteria.where("roomId").is(roomIdStr).and("userId").is(userIdStr)),
            ReadCursorDocument.class
        );
    }
}
