package com.promanage.admin;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.web.PageResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminAuditService auditService;
    private final AdminOutboxService outboxService;

    public AdminController(AdminAuditService auditService, AdminOutboxService outboxService) {
        this.auditService = auditService;
        this.outboxService = outboxService;
    }

    @GetMapping("/audit-logs")
    public PageResponse<AdminDtos.AuditLogResponse> listAuditLogs(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(required = false) String action,
        @RequestParam(required = false) String targetType,
        @RequestParam(required = false) String targetId,
        @RequestParam(required = false) UUID actorUserId,
        @RequestParam(required = false) String actorEmail,
        @RequestParam(required = false) Instant from,
        @RequestParam(required = false) Instant to,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "25") int size
    ) {
        return auditService.listAuditLogs(
            actor,
            action,
            targetType,
            targetId,
            actorUserId,
            actorEmail,
            from,
            to,
            page,
            size
        );
    }

    @GetMapping("/outbox/dead")
    public PageResponse<AdminDtos.DeadOutboxEventResponse> listDeadOutboxEvents(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "25") int size
    ) {
        return outboxService.listDeadEvents(actor, page, size);
    }

    @GetMapping("/outbox/dlq/summary")
    public AdminDtos.DlqSummaryResponse getDlqSummary(
        @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return outboxService.getDlqSummary(actor);
    }

    @PostMapping("/outbox/{eventId}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retryDeadOutboxEvent(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID eventId,
        HttpServletRequest http
    ) {
        outboxService.retryDeadEvent(actor, eventId, resolveClientIp(http));
    }

    private static String resolveClientIp(HttpServletRequest req) {
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return req.getRemoteAddr();
    }
}
