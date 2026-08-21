package com.jobsearcher.mcp;

import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Raw SQL read/write access for the {@code job-searcher} MCP server ({@link ExtensionMcpConfig}) —
 * split into two methods so each MCP tool can only ever run the kind of statement its name promises
 * (an MCP client can't be trusted to self-police "SELECT" vs. "DELETE" the way {@code CLAUDE.md}'s human
 * operator convention does). Single responsibility: validate statement shape and delegate to
 * {@link JdbcTemplate}, the same "manage it ourselves" pattern {@code VacancyScoreCacheService} already
 * uses for raw SQL elsewhere in this app.
 */
@Service
public class DatabaseAccessService {

    private final JdbcTemplate jdbcTemplate;

    public DatabaseAccessService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Runs a read-only statement ({@code SELECT}/{@code WITH}) and returns each row as a column-name map. */
    public List<Map<String, Object>> query(String sql, int maxRows) {
        String trimmed = requireNonBlank(sql).trim();
        String firstWord = firstWord(trimmed);
        if (!firstWord.equals("SELECT") && !firstWord.equals("WITH")) {
            throw new IllegalArgumentException("database_query only accepts SELECT/WITH statements — use database_execute for writes");
        }
        RowMapper<Map<String, Object>> rowMapper = new ColumnMapRowMapper();
        return jdbcTemplate.query(trimmed, (ResultSet rs) -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            int rowNum = 0;
            while (rowNum < maxRows && rs.next()) {
                rows.add(rowMapper.mapRow(rs, rowNum));
                rowNum++;
            }
            return rows;
        });
    }

    /** Runs a mutating statement (INSERT/UPDATE/DELETE/DDL) and returns the affected row count. */
    public int execute(String sql) {
        String trimmed = requireNonBlank(sql).trim();
        String firstWord = firstWord(trimmed);
        if (firstWord.equals("SELECT") || firstWord.equals("WITH")) {
            throw new IllegalArgumentException("database_execute rejects SELECT/WITH statements — use database_query for reads");
        }
        return jdbcTemplate.update(trimmed);
    }

    private static String requireNonBlank(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("sql must not be blank");
        }
        return sql;
    }

    private static String firstWord(String trimmedSql) {
        int end = 0;
        while (end < trimmedSql.length() && !Character.isWhitespace(trimmedSql.charAt(end))) {
            end++;
        }
        return trimmedSql.substring(0, end).toUpperCase(java.util.Locale.ROOT);
    }
}
