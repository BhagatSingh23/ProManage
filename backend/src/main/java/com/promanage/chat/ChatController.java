package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.ChatDtos.ChatMessagePageResponse;
import com.promanage.chat.ChatDtos.ChatMessageResponse;
import com.promanage.chat.ChatDtos.ChatRoomDetailResponse;
import com.promanage.chat.ChatDtos.ChatRoomSummaryResponse;
import com.promanage.chat.ChatDtos.ReadCursorResponse;
import com.promanage.chat.ChatDtos.SendMessageRequest;
import com.promanage.chat.ChatDtos.UpdateReadCursorRequest;
import com.promanage.chat.ChatService.SendMessageResult;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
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

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping
    public List<ChatRoomSummaryResponse> listRooms(@AuthenticationPrincipal AuthenticatedUser actor) {
        return chatService.listMyRooms(actor);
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
}
