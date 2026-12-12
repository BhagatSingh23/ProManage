package com.promanage.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
        HttpSecurity http,
        JwtAuthenticationFilter jwtFilter,
        ProblemSecurityHandlers problemSecurityHandlers
    ) throws Exception {
        return http
            .csrf(AbstractHttpConfigurer::disable)
            // CORS is closed by default: no CorsConfigurationSource is registered, so no
            // cross-origin response headers are emitted. Native clients do not need CORS.
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .headers(headers -> headers
                .contentTypeOptions(options -> {})
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(referrer -> referrer.policy(
                    org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER
                ))
                .httpStrictTransportSecurity(hsts -> hsts
                    .includeSubDomains(true)
                    .maxAgeInSeconds(31_536_000L))
            )
            .exceptionHandling(eh -> eh
                .authenticationEntryPoint(problemSecurityHandlers)
                .accessDeniedHandler(problemSecurityHandlers)
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.POST,
                    "/api/v1/auth/login",
                    "/api/v1/auth/refresh",
                    "/api/v1/auth/activate",
                    "/api/v1/auth/password-reset/request",
                    "/api/v1/auth/password-reset/confirm"
                ).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/github/webhooks/**").permitAll()
                .requestMatchers(HttpMethod.GET,
                    "/actuator/health",
                    "/actuator/health/liveness",
                    "/actuator/health/readiness",
                    "/actuator/info"
                ).permitAll()
                // PM-only endpoints are enforced here as well as with @PreAuthorize on the
                // controller. The filter chain runs before request body parsing, so a
                // non-manager gets 403 instead of a validation error (400).
                .requestMatchers(HttpMethod.GET,
                    "/api/v1/employees",
                    "/api/v1/github/connections",
                    "/api/v1/github/connections/*/repositories",
                    "/api/v1/github/repositories/*/mappings"
                ).hasRole("PM")
                .requestMatchers(HttpMethod.POST,
                    "/api/v1/projects",
                    "/api/v1/projects/current/transfer-pm",
                    "/api/v1/employees",
                    "/api/v1/employees/*/invite",
                    "/api/v1/employees/*/leave",
                    "/api/v1/users/invite",
                    "/api/v1/users/*/suspend",
                    "/api/v1/users/*/reactivate",
                    "/api/v1/teams",
                    "/api/v1/teams/*/archive",
                    "/api/v1/teams/transfer-member",
                    "/api/v1/github/connections",
                    "/api/v1/github/connections/*/rotate-secret",
                    "/api/v1/github/connections/*/repositories"
                ).hasRole("PM")
                .requestMatchers(HttpMethod.PATCH,
                    "/api/v1/employees/*",
                    "/api/v1/teams/*",
                    "/api/v1/github/connections/*"
                ).hasRole("PM")
                .requestMatchers(HttpMethod.PUT,
                    "/api/v1/teams/*/lead",
                    "/api/v1/github/repositories/*/mappings/*"
                ).hasRole("PM")
                .requestMatchers(HttpMethod.DELETE,
                    "/api/v1/github/connections/*",
                    "/api/v1/github/repositories/*",
                    "/api/v1/github/repositories/*/mappings/*"
                ).hasRole("PM")
                .requestMatchers("/api/v1/admin/**").hasRole("PM")
                .requestMatchers("/actuator/**").hasRole("PM")
                .requestMatchers(
                    "/v3/api-docs/**",
                    "/swagger-ui/**",
                    "/swagger-ui.html",
                    "/ws/chat"
                ).permitAll()
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
            .build();
    }
}
