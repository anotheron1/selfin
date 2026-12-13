package ru.selfin.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
class McpWriteQuota {
    static final int DAILY_LIMIT = 300;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    McpWriteQuota(DataSource applicationDataSource, Clock clock) {
        this.jdbc = new JdbcTemplate(applicationDataSource);
        this.clock = clock;
    }

    void record(int rows) {
        if (rows < 1 || !remoteHttp()) return;
        if (rows > DAILY_LIMIT) throw new Exceeded();
        UUID owner = OwnerContext.get();
        Instant now = clock.instant();
        int changed = jdbc.update("""
                INSERT INTO mcp_write_usage (user_id, usage_day, row_count, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_id, usage_day) DO UPDATE
                SET row_count = mcp_write_usage.row_count + EXCLUDED.row_count,
                    updated_at = EXCLUDED.updated_at
                WHERE mcp_write_usage.row_count + EXCLUDED.row_count <= ?
                """, owner, now.atZone(clock.getZone()).toLocalDate(), rows, Timestamp.from(now), DAILY_LIMIT);
        if (changed == 0) throw new Exceeded();
    }

    private static boolean remoteHttp() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken jwt
                && "selfin-mcp".equals(jwt.getToken().getClaimAsString("azp"));
    }

    static final class Exceeded extends ResponseStatusException {
        Exceeded() {
            super(HttpStatus.TOO_MANY_REQUESTS, "MCP daily write quota exceeded");
        }
    }
}
