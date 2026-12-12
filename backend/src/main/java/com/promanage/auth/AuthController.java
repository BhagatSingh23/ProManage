package com.promanage.auth;

import com.promanage.auth.AuthDtos.ActivateRequest;
import com.promanage.auth.AuthDtos.ActivationResponse;
import com.promanage.auth.AuthDtos.AuthResponse;
import com.promanage.auth.AuthDtos.ChangePasswordRequest;
import com.promanage.auth.AuthDtos.LoginRequest;
import com.promanage.auth.AuthDtos.LogoutRequest;
import com.promanage.auth.AuthDtos.MessageResponse;
import com.promanage.auth.AuthDtos.PasswordResetConfirmRequest;
import com.promanage.auth.AuthDtos.PasswordResetRequest;
import com.promanage.auth.AuthDtos.RefreshRequest;
import com.promanage.auth.AuthDtos.UserSummary;
import com.promanage.common.web.ApiRateLimiter;
import com.promanage.common.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final ClientIpResolver clientIpResolver;
    private final ApiRateLimiter apiRateLimiter;

    public AuthController(
        AuthService authService,
        ClientIpResolver clientIpResolver,
        ApiRateLimiter apiRateLimiter
    ) {
        this.authService = authService;
        this.clientIpResolver = clientIpResolver;
        this.apiRateLimiter = apiRateLimiter;
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        return authService.login(req, resolveClientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest req, HttpServletRequest http) {
        apiRateLimiter.check("refresh", resolveClientIp(http));
        return authService.refresh(req, resolveClientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
        @AuthenticationPrincipal AuthenticatedUser principal,
        @Valid @RequestBody LogoutRequest req,
        HttpServletRequest http
    ) {
        authService.logout(principal, req, resolveClientIp(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(
        @AuthenticationPrincipal AuthenticatedUser principal,
        HttpServletRequest http
    ) {
        authService.logoutAll(principal, resolveClientIp(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/change-password")
    public MessageResponse changePassword(
        @AuthenticationPrincipal AuthenticatedUser principal,
        @Valid @RequestBody ChangePasswordRequest req,
        HttpServletRequest http
    ) {
        return authService.changePassword(principal, req, resolveClientIp(http));
    }

    @PostMapping("/activate")
    public ActivationResponse activate(@Valid @RequestBody ActivateRequest req, HttpServletRequest http) {
        apiRateLimiter.check("activate", resolveClientIp(http));
        return authService.activate(req, resolveClientIp(http));
    }

    @PostMapping("/password-reset/request")
    public ResponseEntity<MessageResponse> requestPasswordReset(
        @Valid @RequestBody PasswordResetRequest req,
        HttpServletRequest http
    ) {
        String clientIp = resolveClientIp(http);
        apiRateLimiter.check("password-reset-request", clientIp, req.email() == null ? "" : req.email().trim().toLowerCase());
        return ResponseEntity.accepted().body(authService.requestPasswordReset(req, clientIp));
    }

    @PostMapping("/password-reset/confirm")
    public MessageResponse confirmPasswordReset(
        @Valid @RequestBody PasswordResetConfirmRequest req,
        HttpServletRequest http
    ) {
        apiRateLimiter.check("password-reset-confirm", resolveClientIp(http));
        return authService.confirmPasswordReset(req, resolveClientIp(http));
    }

    @GetMapping("/me")
    public UserSummary me(@AuthenticationPrincipal AuthenticatedUser principal) {
        return authService.me(principal);
    }

    private String resolveClientIp(HttpServletRequest request) {
        return clientIpResolver.resolveTrusted(request);
    }
}
