package com.promanage.chat;

import com.promanage.config.AppProperties;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Redis read-through cache for Postgres chat membership and Mongo-derived unread counts.
 * Every cached entry is strictly rebuildable from Postgres/Mongo on cache miss or Redis flush.
 */
@Service
public class ChatCacheService {

    private static final Logger log = LoggerFactory.getLogger(ChatCacheService.class);
    private static final String MEMBER_KEY_PREFIX = "promanage:chat:member:";
    private static final String UNREAD_USER_HASH_PREFIX = "promanage:chat:unread:user:";

    private final StringRedisTemplate redisTemplate;
    private final ChatMemberRepository chatMemberRepository;
    private final ChatRoomRepository chatRoomRepository;
    private final ChatRealtimePublisher realtimePublisher;
    private final AppProperties properties;

    public ChatCacheService(
        StringRedisTemplate redisTemplate,
        ChatMemberRepository chatMemberRepository,
        ChatRoomRepository chatRoomRepository,
        ChatRealtimePublisher realtimePublisher,
        AppProperties properties
    ) {
        this.redisTemplate = redisTemplate;
        this.chatMemberRepository = chatMemberRepository;
        this.chatRoomRepository = chatRoomRepository;
        this.realtimePublisher = realtimePublisher;
        this.properties = properties;
    }

    public boolean isMember(UUID roomId, UUID userId) {
        String key = memberKey(roomId, userId);
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if ("1".equals(cached)) {
                return true;
            }
            if ("0".equals(cached)) {
                return false;
            }
        } catch (Exception ex) {
            log.debug("Redis membership cache read failed for room={} user={}", roomId, userId, ex);
        }

        boolean exists = chatMemberRepository.existsByRoomIdAndUserId(roomId, userId);
        try {
            Duration ttl = properties.getChat().getMembershipCacheTtl();
            redisTemplate.opsForValue().set(key, exists ? "1" : "0", ttl);
        } catch (Exception ex) {
            log.debug("Redis membership cache write failed for room={} user={}", roomId, userId, ex);
        }
        return exists;
    }

    public Map<UUID, Long> getCachedUnreadCounts(UUID userId, List<UUID> roomIds) {
        Map<UUID, Long> result = new HashMap<>();
        if (roomIds.isEmpty()) {
            return result;
        }
        String hashKey = unreadHashKey(userId);
        List<Object> fields = roomIds.stream().map(id -> (Object) id.toString()).toList();
        try {
            List<Object> values = redisTemplate.opsForHash().multiGet(hashKey, fields);
            for (int i = 0; i < roomIds.size() && i < values.size(); i++) {
                Object val = values.get(i);
                if (val != null) {
                    result.put(roomIds.get(i), Long.parseLong(val.toString()));
                }
            }
        } catch (Exception ex) {
            log.debug("Redis unread cache read failed for user={}", userId, ex);
        }
        return result;
    }

    public void cacheUnreadCounts(UUID userId, Map<UUID, Long> counts) {
        if (counts.isEmpty()) {
            return;
        }
        String hashKey = unreadHashKey(userId);
        Map<String, String> encoded = new HashMap<>();
        counts.forEach((roomId, count) -> encoded.put(roomId.toString(), Long.toString(count)));
        try {
            redisTemplate.opsForHash().putAll(hashKey, encoded);
            redisTemplate.expire(hashKey, properties.getChat().getUnreadCacheTtl());
        } catch (Exception ex) {
            log.debug("Redis unread cache write failed for user={}", userId, ex);
        }
    }

    public void cacheSingleUnreadCount(UUID userId, UUID roomId, long count) {
        String hashKey = unreadHashKey(userId);
        try {
            redisTemplate.opsForHash().put(hashKey, roomId.toString(), Long.toString(count));
            redisTemplate.expire(hashKey, properties.getChat().getUnreadCacheTtl());
        } catch (Exception ex) {
            log.debug("Redis single unread write failed for user={} room={}", userId, roomId, ex);
        }
    }

    public void invalidateUnreadForUsers(UUID roomId, Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        String roomField = roomId.toString();
        for (UUID userId : userIds) {
            try {
                redisTemplate.opsForHash().delete(unreadHashKey(userId), roomField);
            } catch (Exception ex) {
                log.debug("Redis unread invalidation failed for user={} room={}", userId, roomId, ex);
            }
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRoomReconciled(ChatRoomReconciledEvent event) {
        String roomName = chatRoomRepository.findById(event.roomId())
            .map(ChatRoomEntity::getName)
            .orElse(null);
        for (UUID added : event.addedUserIds()) {
            evictMemberAndUnread(event.roomId(), added);
            if (roomName != null) {
                realtimePublisher.publishControlEvent(new ChatControlEvent(
                    ChatControlEvent.ROOM_ADDED,
                    added,
                    event.roomId(),
                    "membership_added",
                    roomName
                ));
            }
        }
        for (UUID removed : event.removedUserIds()) {
            evictMemberAndUnread(event.roomId(), removed);
            realtimePublisher.publishControlEvent(
                new ChatControlEvent(ChatControlEvent.ACCESS_REVOKED, removed, event.roomId(), "membership_removed")
            );
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUserSuspended(UserSuspendedApplicationEvent event) {
        realtimePublisher.publishControlEvent(
            new ChatControlEvent(ChatControlEvent.USER_SUSPENDED, event.userId(), null, event.reason())
        );
    }

    private void evictMemberAndUnread(UUID roomId, UUID userId) {
        try {
            redisTemplate.delete(memberKey(roomId, userId));
            redisTemplate.opsForHash().delete(unreadHashKey(userId), roomId.toString());
        } catch (Exception ex) {
            log.debug("Redis post-commit eviction failed for room={} user={}", roomId, userId, ex);
        }
    }

    private static String memberKey(UUID roomId, UUID userId) {
        return MEMBER_KEY_PREFIX + roomId + ":" + userId;
    }

    private static String unreadHashKey(UUID userId) {
        return UNREAD_USER_HASH_PREFIX + userId;
    }
}
