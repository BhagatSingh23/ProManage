package com.promanage.chat;

import com.promanage.user.GlobalRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ChatDtos {

    private ChatDtos() {}

    public record ChatRoomSummaryResponse(
        UUID id,
        UUID projectId,
        UUID teamId,
        ChatRoomType roomType,
        String name,
        ChatRoomStatus status,
        int memberCount,
        long latestSeq,
        long lastReadSeq,
        long unreadCount,
        ChatMessageResponse lastMessage,
        Instant updatedAt
    ) {}

    public record ChatRoomDetailResponse(
        UUID id,
        UUID projectId,
        UUID teamId,
        ChatRoomType roomType,
        String name,
        ChatRoomStatus status,
        long latestSeq,
        long lastReadSeq,
        long unreadCount,
        List<ChatMemberResponse> members,
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record ChatMemberResponse(
        UUID userId,
        String fullName,
        String email,
        GlobalRole globalRole,
        Instant joinedAt
    ) {}

    public record ChatReplyPreviewResponse(
        String messageId,
        long seq,
        String senderType,
        UUID senderUserId,
        String senderName,
        String body
    ) {}

    public record ChatMessageResponse(
        String messageId,
        String clientMessageId,
        UUID roomId,
        long seq,
        String senderType,
        UUID senderUserId,
        String senderName,
        String senderSnapshotName,
        String systemEventType,
        String body,
        ChatReplyPreviewResponse replyTo,
        ChatGithubMetadata github,
        Instant createdAt
    ) {}

    public record ChatMessagePageResponse(
        UUID roomId,
        List<ChatMessageResponse> items,
        long latestSeq,
        Long oldestSeq,
        Long newestSeq,
        boolean hasMore
    ) {}

    public record SendMessageRequest(
        @NotBlank(message = "Message body is required.") String body,
        UUID replyToMessageId,
        UUID clientMessageId
    ) {}

    public record UpdateReadCursorRequest(
        @NotNull(message = "lastReadMessageId is required.") UUID lastReadMessageId
    ) {}

    public record ReadCursorResponse(
        UUID roomId,
        String lastReadMessageId,
        long lastReadSeq,
        long unreadCount,
        Instant updatedAt
    ) {}
}
