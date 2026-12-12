package com.promanage.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.error.ApiException;
import com.promanage.common.web.PageResponse;
import com.promanage.user.GlobalRole;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AdminAuditService {

    private static final List<String> SECRET_KEY_FRAGMENTS = List.of(
        "password",
        "secret",
        "token",
        "credential",
        "apikey",
        "api_key",
        "privatekey",
        "private_key",
        "authorization",
        "encrypted"
    );

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AdminAuditService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminDtos.AuditLogResponse> listAuditLogs(
        AuthenticatedUser actor,
        String action,
        String targetType,
        String targetId,
        UUID actorUserId,
        String actorEmail,
        Instant from,
        Instant to,
        int page,
        int size
    ) {
        if (actor.globalRole() != GlobalRole.PM) {
            throw new ApiException(HttpStatus.FORBIDDEN, "about:blank", "Forbidden", "PM role required.");
        }

        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (StringUtils.hasText(action)) {
            where.append(" AND action = ?");
            params.add(action.trim());
        }
        if (StringUtils.hasText(targetType)) {
            where.append(" AND target_type = ?");
            params.add(targetType.trim());
        }
        if (StringUtils.hasText(targetId)) {
            where.append(" AND target_id = ?");
            params.add(targetId.trim());
        }
        if (actorUserId != null) {
            where.append(" AND actor_user_id = ?");
            params.add(actorUserId);
        }
        if (StringUtils.hasText(actorEmail)) {
            where.append(" AND LOWER(actor_email) LIKE LOWER(?)");
            params.add("%" + actorEmail.trim() + "%");
        }
        if (from != null) {
            where.append(" AND created_at >= ?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            params.add(Timestamp.from(to));
        }

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs" + where,
            Long.class,
            params.toArray()
        );
        long totalElements = total == null ? 0L : total;
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add(safePage * safeSize);

        List<AdminDtos.AuditLogResponse> items = jdbcTemplate.query(
            """
            SELECT id, project_id, actor_user_id, actor_email, action,
                   target_type, target_id, correlation_id, ip_address, metadata::text, created_at
            FROM audit_logs
            """ + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
            (rs, rowNum) -> new AdminDtos.AuditLogResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("actor_user_id", UUID.class),
                rs.getString("actor_email"),
                rs.getString("action"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                rs.getString("correlation_id"),
                rs.getString("ip_address"),
                parseAndRedact(rs.getString("metadata")),
                rs.getTimestamp("created_at").toInstant()
            ),
            pageParams.toArray()
        );

        return new PageResponse<>(items, safePage, safeSize, totalElements, totalPages);
    }

    private Map<String, Object> parseAndRedact(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<>() {});
            return redactMap(raw);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static Map<String, Object> redactMap(Map<?, ?> raw) {
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toString();
            if (isSecretKey(key)) {
                sanitized.put(key, "[REDACTED]");
            } else {
                sanitized.put(key, redactValue(entry.getValue()));
            }
        }
        return sanitized;
    }

    private static Object redactValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return redactMap(map);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(redactValue(item));
            }
            return out;
        }
        return value;
    }

    private static boolean isSecretKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String fragment : SECRET_KEY_FRAGMENTS) {
            if (lower.contains(fragment)) {
                return true;
            }
        }
        return false;
    }
}
