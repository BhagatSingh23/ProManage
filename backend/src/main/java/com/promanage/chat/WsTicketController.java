package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.WsTicketService.WsTicketResponse;
import com.promanage.common.web.ApiRateLimiter;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ws")
public class WsTicketController {

    private final WsTicketService ticketService;
    private final ApiRateLimiter apiRateLimiter;

    public WsTicketController(WsTicketService ticketService, ApiRateLimiter apiRateLimiter) {
        this.ticketService = ticketService;
        this.apiRateLimiter = apiRateLimiter;
    }

    @PostMapping("/ticket")
    public WsTicketResponse issueTicket(@AuthenticationPrincipal AuthenticatedUser actor) {
        apiRateLimiter.check("ws-ticket", actor.userId().toString());
        return ticketService.issueTicket(actor);
    }
}
