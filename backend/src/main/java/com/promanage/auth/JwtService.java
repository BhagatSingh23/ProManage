package com.promanage.auth;

import com.promanage.config.AppProperties;
import com.promanage.user.GlobalRole;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final AppProperties properties;
    private final Clock clock;

    public JwtService(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.signingKey = Keys.hmacShaKeyFor(
            properties.getSecurity().getJwt().getSecret().getBytes(StandardCharsets.UTF_8)
        );
    }

    public String issueAccessToken(UUID userId, String email, GlobalRole role) {
        Instant now = Instant.now(clock);
        Instant exp = now.plus(properties.getSecurity().getJwt().getAccessTokenTtl());
        return Jwts.builder()
            .id(UUID.randomUUID().toString())
            .issuer(properties.getSecurity().getJwt().getIssuer())
            .subject(userId.toString())
            .claim("email", email)
            .claim("role", role.name())
            .issuedAt(Date.from(now))
            .expiration(Date.from(exp))
            .signWith(signingKey, Jwts.SIG.HS256)
            .compact();
    }

    public Claims parseAndVerify(String token) throws JwtException {
        return Jwts.parser()
            .verifyWith(signingKey)
            .requireIssuer(properties.getSecurity().getJwt().getIssuer())
            .clock(() -> Date.from(Instant.now(clock)))
            .build()
            .parseSignedClaims(token)
            .getPayload();
    }
}
