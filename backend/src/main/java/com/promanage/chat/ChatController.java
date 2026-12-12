package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.ChatDtos.ChatMessagePageResponse;
import com.promanage.chat.ChatDtos.ChatMessageResponse;
import com.promanage.chat.ChatDtos.ChatRoomDetailResponse;
import com.promanage.chat.ChatDtos.ChatRoomSummaryResponse;
import com.promanage.chat.ChatDtos.EditMessageRequest;
import com.promanage.chat.ChatDtos.PresignAttachmentRequest;
import com.promanage.chat.ChatDtos.PresignAttachmentResponse;
import com.promanage.chat.ChatDtos.ReadCursorResponse;
import com.promanage.chat.ChatDtos.SendMessageRequest;
import com.promanage.chat.ChatDtos.UpdateReadCursorRequest;
import com.promanage.chat.ChatService.SendMessageResult;
import com.promanage.common.web.ApiRateLimiter;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/chats")
public class ChatController {

    private final ChatService chatService;
    private final ChatAttachmentService attachmentService;
    private final ApiRateLimiter apiRateLimiter;

    public ChatController(
        ChatService chatService,
        ChatAttachmentService attachmentService,
        ApiRateLimiter apiRateLimiter
    ) {
        this.chatService = chatService;
        this.attachmentService = attachmentService;
        this.apiRateLimiter = apiRateLimiter;
    }

    @GetMapping
    public ResponseEntity<List<ChatRoomSummaryResponse>> listRooms(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer size
    ) {
        ChatService.ChatRoomSlice slice = chatService.listMyRoomsPage(actor, page, size);
        return ResponseEntity.ok()
            .header("X-Total-Count", String.valueOf(slice.totalCount()))
            .header("X-Has-More", String.valueOf(slice.hasMore()))
            .body(slice.items());
    }

    @GetMapping("/{roomId}")
    public ChatRoomDetailResponse getRoom(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId
    ) {
        return chatService.getRoomDetail(actor, roomId);
    }

    @GetMapping("/{roomId}/messages")
    public ChatMessagePageResponse listMessages(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @RequestParam(required = false) Long beforeSeq,
        @RequestParam(required = false) Long afterSeq,
        @RequestParam(required = false) Integer limit
    ) {
        return chatService.listMessages(actor, roomId, beforeSeq, afterSeq, limit);
    }

    @PostMapping("/{roomId}/messages")
    public ResponseEntity<ChatMessageResponse> sendMessage(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @Valid @RequestBody SendMessageRequest req
    ) {
        SendMessageResult result = chatService.sendMessage(actor, roomId, req);
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
            .body(result.message());
    }

    @PostMapping("/{roomId}/read")
    public ReadCursorResponse updateReadCursor(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @Valid @RequestBody UpdateReadCursorRequest req
    ) {
        return chatService.updateReadCursor(actor, roomId, req);
    }

    @PatchMapping("/{roomId}/messages/{messageId}")
    public ChatMessageResponse editMessage(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @PathVariable UUID messageId,
        @Valid @RequestBody EditMessageRequest req
    ) {
        return chatService.editMessage(actor, roomId, messageId, req);
    }

    @DeleteMapping("/{roomId}/messages/{messageId}")
    public ChatMessageResponse deleteMessage(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @PathVariable UUID messageId
    ) {
        return chatService.deleteMessage(actor, roomId, messageId);
    }

    @GetMapping("/{roomId}/messages/search")
    public ChatMessagePageResponse searchMessages(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @RequestParam(required = false) String q,
        @RequestParam(required = false) Long beforeSeq,
        @RequestParam(required = false) Integer limit
    ) {
        apiRateLimiter.check("chat-search", actor.userId().toString());
        return chatService.searchMessages(actor, roomId, q, beforeSeq, limit);
    }

    @PostMapping("/{roomId}/attachments/presign")
    public ResponseEntity<PresignAttachmentResponse> presignAttachment(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID roomId,
        @Valid @RequestBody PresignAttachmentRequest req
    ) {
        apiRateLimiter.check("attachment-presign", actor.userId().toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(attachmentService.presignUpload(actor, roomId, req));
    }
}
