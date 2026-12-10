package com.promanage.chat;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.WsTicketService.WsTicketResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ws")
public class WsTicketController {

    private final WsTicketService ticketService;

    public WsTicketController(WsTicketService ticketService) {
        this.ticketService = ticketService;
    }

    @PostMapping("/ticket")
    public WsTicketResponse issueTicket(@AuthenticationPrincipal AuthenticatedUser actor) {
        return ticketService.issueTicket(actor);
    }
}
