package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.ChatDtos.ChatAttachmentResponse;
import com.promanage.chat.ChatDtos.PresignAttachmentRequest;
import com.promanage.chat.ChatDtos.PresignAttachmentResponse;
import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class ChatAttachmentService {

    public static final int MAX_ATTACHMENTS_PER_MESSAGE = 5;
    public static final Set<String> ALLOWED_MIME_TYPES = Set.of(
        "image/png",
        "image/jpeg",
        "image/webp",
        "application/pdf",
        "text/plain"
    );

    private static final Logger log = LoggerFactory.getLogger(ChatAttachmentService.class);

    private final ChatRoomRepository chatRoomRepository;
    private final ChatMemberRepository chatMemberRepository;
    private final AttachmentStorage attachmentStorage;
    private final MongoTemplate mongoTemplate;
    private final AppProperties properties;
    private final Clock clock;

    public ChatAttachmentService(
        ChatRoomRepository chatRoomRepository,
        ChatMemberRepository chatMemberRepository,
        AttachmentStorage attachmentStorage,
        MongoTemplate mongoTemplate,
        AppProperties properties,
        Clock clock
    ) {
        this.chatRoomRepository = chatRoomRepository;
        this.chatMemberRepository = chatMemberRepository;
        this.attachmentStorage = attachmentStorage;
        this.mongoTemplate = mongoTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    public PresignAttachmentResponse presignUpload(
        AuthenticatedUser actor,
        UUID roomId,
        PresignAttachmentRequest req
    ) {
        ChatRoomEntity room = chatRoomRepository.findById(roomId)
            .orElseThrow(() -> ApiException.notFound("chat-room-not-found", "Not Found", "Chat room not found."));
        if (!chatMemberRepository.existsByRoomIdAndUserId(roomId, actor.userId())) {
            throw ApiException.notFound("chat-room-not-found", "Not Found", "Chat room not found.");
        }
        if (room.getStatus() == ChatRoomStatus.READ_ONLY) {
            throw ApiException.conflict(
                "room-read-only",
                "Conflict",
                "Cannot upload attachments to an archived team's read-only chat."
            );
        }

        String mime = normalizeMime(req.contentType());
        if (!ALLOWED_MIME_TYPES.contains(mime)) {
            throw ApiException.badRequest(
                "unsupported-attachment-type",
                "Bad Request",
                "Unsupported attachment MIME type: " + req.contentType()
            );
        }

        long maxBytes = properties.getStorage().getMinio().getMaxFileBytes();
        if (req.sizeBytes() <= 0 || req.sizeBytes() > maxBytes) {
            throw ApiException.badRequest(
                "invalid-attachment-size",
                "Bad Request",
                "Attachment size must be between 1 and " + maxBytes + " bytes."
            );
        }

        String safeName = sanitizeFileName(req.fileName());
        UUID attachmentId = UUID.randomUUID();
        String objectKey = "chat/" + roomId + "/" + actor.userId() + "/" + attachmentId;
        Instant now = Instant.now(clock);
        var putTtl = properties.getStorage().getMinio().getPresignPutTtl();
        Instant expiresAt = now.plus(putTtl);

        String uploadUrl = attachmentStorage.generatePresignedUploadUrl(objectKey, mime, putTtl);

        PendingAttachmentDocument pending = new PendingAttachmentDocument();
        pending.setAttachmentId(attachmentId.toString());
        pending.setRoomId(roomId.toString());
        pending.setUploaderUserId(actor.userId().toString());
        pending.setObjectKey(objectKey);
        pending.setFileName(safeName);
        pending.setDeclaredContentType(mime);
        pending.setDeclaredSizeBytes(req.sizeBytes());
        pending.setCreatedAt(now);
        pending.setExpiresAt(expiresAt);
        mongoTemplate.insert(pending);

        return new PresignAttachmentResponse(
            attachmentId.toString(),
            objectKey,
            uploadUrl,
            mime,
            maxBytes,
            expiresAt
        );
    }

    public List<ChatAttachmentMetadata> verifyAndConsume(
        UUID roomId,
        UUID actorUserId,
        List<UUID> attachmentIds
    ) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        if (attachmentIds.size() > MAX_ATTACHMENTS_PER_MESSAGE) {
            throw ApiException.badRequest(
                "too-many-attachments",
                "Bad Request",
                "A message can have at most " + MAX_ATTACHMENTS_PER_MESSAGE + " attachments."
            );
        }
        Set<UUID> unique = new HashSet<>(attachmentIds);
        if (unique.size() != attachmentIds.size()) {
            throw ApiException.badRequest(
                "duplicate-attachment-id",
                "Bad Request",
                "Duplicate attachment IDs are not allowed."
            );
        }

        Instant now = Instant.now(clock);
        long maxBytes = properties.getStorage().getMinio().getMaxFileBytes();
        String roomIdStr = roomId.toString();
        String actorIdStr = actorUserId.toString();
        List<ChatAttachmentMetadata> verified = new ArrayList<>(attachmentIds.size());

        for (UUID attachmentId : attachmentIds) {
            PendingAttachmentDocument pending = mongoTemplate.findOne(
                Query.query(Criteria.where("attachmentId").is(attachmentId.toString())),
                PendingAttachmentDocument.class
            );
            if (pending == null) {
                throw ApiException.badRequest(
                    "invalid-attachment-reference",
                    "Bad Request",
                    "Unknown attachment reference: " + attachmentId
                );
            }
            if (!actorIdStr.equals(pending.getUploaderUserId())) {
                throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "attachment-forbidden",
                    "Forbidden",
                    "Cannot attach an upload belonging to another user."
                );
            }
            if (!roomIdStr.equals(pending.getRoomId())) {
                throw ApiException.badRequest(
                    "attachment-room-mismatch",
                    "Bad Request",
                    "Attachment upload does not belong to this chat room."
                );
            }
            if (pending.getConsumedAt() != null) {
                throw ApiException.conflict(
                    "attachment-already-used",
                    "Conflict",
                    "Attachment reference has already been used."
                );
            }
            if (pending.getExpiresAt() == null || !pending.getExpiresAt().isAfter(now)) {
                throw ApiException.badRequest(
                    "attachment-upload-expired",
                    "Bad Request",
                    "Attachment upload reference has expired."
                );
            }

            AttachmentStorage.StoredObjectMetadata stat = attachmentStorage.statObject(pending.getObjectKey())
                .orElseThrow(() -> ApiException.badRequest(
                    "attachment-not-uploaded",
                    "Bad Request",
                    "Attachment object has not been uploaded."
                ));

            if (stat.sizeBytes() <= 0 || stat.sizeBytes() > maxBytes) {
                attachmentStorage.deleteObject(pending.getObjectKey());
                throw ApiException.badRequest(
                    "attachment-size-exceeded",
                    "Bad Request",
                    "Uploaded object size exceeds maximum allowed " + maxBytes + " bytes."
                );
            }

            String actualMime = normalizeMime(stat.contentType());
            if (!ALLOWED_MIME_TYPES.contains(actualMime) || !actualMime.equals(pending.getDeclaredContentType())) {
                attachmentStorage.deleteObject(pending.getObjectKey());
                throw ApiException.badRequest(
                    "attachment-type-mismatch",
                    "Bad Request",
                    "Uploaded object content type does not match allowed declaration."
                );
            }

            PendingAttachmentDocument claimed = mongoTemplate.findAndModify(
                Query.query(
                    Criteria.where("attachmentId").is(attachmentId.toString())
                        .and("consumedAt").is(null)
                ),
                new Update().set("consumedAt", now),
                FindAndModifyOptions.options().returnNew(true),
                PendingAttachmentDocument.class
            );
            if (claimed == null) {
                throw ApiException.conflict(
                    "attachment-already-used",
                    "Conflict",
                    "Attachment reference has already been used."
                );
            }

            verified.add(new ChatAttachmentMetadata(
                pending.getAttachmentId(),
                pending.getObjectKey(),
                pending.getFileName(),
                actualMime,
                stat.sizeBytes()
            ));
        }

        return verified;
    }

    public List<ChatAttachmentResponse> hydrateAttachments(ChatMessageDocument doc) {
        if (doc.getDeletedAt() != null || doc.getAttachments() == null || doc.getAttachments().isEmpty()) {
            return List.of();
        }
        var getTtl = properties.getStorage().getMinio().getPresignGetTtl();
        List<ChatAttachmentResponse> out = new ArrayList<>(doc.getAttachments().size());
        for (ChatAttachmentMetadata m : doc.getAttachments()) {
            String url = attachmentStorage.generatePresignedDownloadUrl(
                m.getObjectKey(),
                m.getFileName(),
                m.getContentType(),
                getTtl
            );
            out.add(new ChatAttachmentResponse(
                m.getAttachmentId(),
                m.getFileName(),
                m.getContentType(),
                m.getSizeBytes(),
                url
            ));
        }
        return out;
    }

    public void deleteMessageAttachments(ChatMessageDocument doc) {
        if (doc.getAttachments() == null || doc.getAttachments().isEmpty()) {
            return;
        }
        for (ChatAttachmentMetadata m : doc.getAttachments()) {
            attachmentStorage.deleteObject(m.getObjectKey());
        }
    }

    @Scheduled(fixedDelayString = "${app.storage.minio.cleanup-interval:15m}")
    public int cleanupAbandonedUploads() {
        Instant cutoff = Instant.now(clock).minus(properties.getStorage().getMinio().getAbandonedUploadTtl());
        List<PendingAttachmentDocument> stale = mongoTemplate.find(
            Query.query(Criteria.where("consumedAt").is(null).and("expiresAt").lt(cutoff)),
            PendingAttachmentDocument.class
        );
        int cleaned = 0;
        for (PendingAttachmentDocument doc : stale) {
            attachmentStorage.deleteObject(doc.getObjectKey());
            mongoTemplate.remove(doc);
            cleaned++;
        }
        if (cleaned > 0) {
            log.info("Cleaned up {} abandoned pending chat attachments", cleaned);
        }
        return cleaned;
    }

    private static String normalizeMime(String raw) {
        if (raw == null) {
            return "";
        }
        int semi = raw.indexOf(';');
        String base = semi >= 0 ? raw.substring(0, semi) : raw;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private static String sanitizeFileName(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw ApiException.badRequest("invalid-file-name", "Bad Request", "File name is required.");
        }
        String base = raw.replace('\\', '/');
        int lastSlash = base.lastIndexOf('/');
        if (lastSlash >= 0) {
            base = base.substring(lastSlash + 1);
        }
        base = base.replaceAll("[\\p{Cntrl}]", "").trim();
        if (!StringUtils.hasText(base)) {
            throw ApiException.badRequest("invalid-file-name", "Bad Request", "File name is invalid.");
        }
        return base.length() <= 200 ? base : base.substring(0, 200);
    }
}
