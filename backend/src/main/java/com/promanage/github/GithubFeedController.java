package com.promanage.github;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.github.GithubFeedDtos.FeedPageResponse;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/github/feed")
public class GithubFeedController {

    private final GithubFeedService feedService;

    public GithubFeedController(GithubFeedService feedService) {
        this.feedService = feedService;
    }

    @GetMapping
    public FeedPageResponse feed(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(required = false) UUID teamId,
        @RequestParam(required = false) UUID repositoryId,
        @RequestParam(required = false) String eventType,
        @RequestParam(name = "actor", required = false) String actorLogin,
        @RequestParam(required = false) String before,
        @RequestParam(required = false) Integer limit,
        @RequestParam(required = false) String scope
    ) {
        return feedService.feed(actor, teamId, repositoryId, eventType, actorLogin, before, limit, scope);
    }
}
