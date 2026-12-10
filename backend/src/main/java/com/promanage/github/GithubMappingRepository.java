package com.promanage.github;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GithubMappingRepository {

    public record MappingRow(
        UUID id,
        UUID projectId,
        UUID repositoryId,
        UUID teamId,
        List<String> eventTypes,
        List<String> branchPatterns,
        List<String> labels,
        UUID createdByUserId,
        Instant createdAt,
        Instant updatedAt
    ) {}

    private final JdbcTemplate jdbcTemplate;

    public GithubMappingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<MappingRow> findAllByRepository(UUID repositoryId) {
        return jdbcTemplate.query(
            """
            SELECT id, project_id, repository_id, team_id, event_types, branch_patterns, labels,
                   created_by_user_id, created_at, updated_at
            FROM repository_team_mappings
            WHERE repository_id = ?
            ORDER BY created_at ASC
            """,
            (rs, rowNum) -> new MappingRow(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("repository_id", UUID.class),
                rs.getObject("team_id", UUID.class),
                toList(rs.getArray("event_types")),
                toList(rs.getArray("branch_patterns")),
                toList(rs.getArray("labels")),
                rs.getObject("created_by_user_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()
            ),
            repositoryId
        );
    }

    public Optional<MappingRow> findByRepositoryAndTeam(UUID repositoryId, UUID teamId) {
        List<MappingRow> rows = jdbcTemplate.query(
            """
            SELECT id, project_id, repository_id, team_id, event_types, branch_patterns, labels,
                   created_by_user_id, created_at, updated_at
            FROM repository_team_mappings
            WHERE repository_id = ? AND team_id = ?
            """,
            (rs, rowNum) -> new MappingRow(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("repository_id", UUID.class),
                rs.getObject("team_id", UUID.class),
                toList(rs.getArray("event_types")),
                toList(rs.getArray("branch_patterns")),
                toList(rs.getArray("labels")),
                rs.getObject("created_by_user_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()
            ),
            repositoryId,
            teamId
        );
        return rows.stream().findFirst();
    }

    public boolean insertIfAbsent(
        UUID id,
        UUID projectId,
        UUID repositoryId,
        UUID teamId,
        List<String> eventTypes,
        List<String> branchPatterns,
        List<String> labels,
        UUID createdByUserId,
        Instant now
    ) {
        int rows = jdbcTemplate.update(
            """
            INSERT INTO repository_team_mappings (
                id, project_id, repository_id, team_id, event_types, branch_patterns, labels,
                created_by_user_id, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (repository_id, team_id) DO NOTHING
            """,
            ps -> {
                ps.setObject(1, id);
                ps.setObject(2, projectId);
                ps.setObject(3, repositoryId);
                ps.setObject(4, teamId);
                setArray(ps, 5, eventTypes);
                setArray(ps, 6, branchPatterns);
                setArray(ps, 7, labels);
                ps.setObject(8, createdByUserId);
                ps.setTimestamp(9, Timestamp.from(now));
                ps.setTimestamp(10, Timestamp.from(now));
            }
        );
        return rows == 1;
    }

    public int update(
        UUID repositoryId,
        UUID teamId,
        List<String> eventTypes,
        List<String> branchPatterns,
        List<String> labels,
        Instant now
    ) {
        return jdbcTemplate.update(
            """
            UPDATE repository_team_mappings
            SET event_types = ?, branch_patterns = ?, labels = ?, updated_at = ?
            WHERE repository_id = ? AND team_id = ?
            """,
            ps -> {
                setArray(ps, 1, eventTypes);
                setArray(ps, 2, branchPatterns);
                setArray(ps, 3, labels);
                ps.setTimestamp(4, Timestamp.from(now));
                ps.setObject(5, repositoryId);
                ps.setObject(6, teamId);
            }
        );
    }

    public int delete(UUID repositoryId, UUID teamId) {
        return jdbcTemplate.update(
            "DELETE FROM repository_team_mappings WHERE repository_id = ? AND team_id = ?",
            repositoryId,
            teamId
        );
    }

    public long countByRepository(UUID repositoryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM repository_team_mappings WHERE repository_id = ?",
            Long.class,
            repositoryId
        );
        return count == null ? 0L : count;
    }

    private static void setArray(PreparedStatement ps, int index, List<String> values) throws java.sql.SQLException {
        Array array = ps.getConnection().createArrayOf("text", values.toArray());
        ps.setArray(index, array);
    }

    private static List<String> toList(Array array) {
        if (array == null) {
            return List.of();
        }
        try {
            Object raw = array.getArray();
            if (raw instanceof String[] values) {
                return Arrays.asList(values);
            }
            if (raw instanceof Object[] values) {
                return Arrays.stream(values).map(String::valueOf).toList();
            }
            return List.of();
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("Failed to read text[] mapping column", ex);
        }
    }
}
