package ru.selfin.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.repository.McpWriteUsageRepository;

import java.time.Clock;
import java.time.Instant;

@Service
class McpWriteQuota {
    static final int DAILY_LIMIT = 300;

    private final McpWriteUsageRepository usage;
    private final Clock clock;

    McpWriteQuota(McpWriteUsageRepository usage, Clock clock) {
        this.usage = usage;
        this.clock = clock;
    }

    void record(int rows) {
        if (rows < 1 || !remoteHttp()) return;
        if (rows > DAILY_LIMIT) throw new Exceeded();
        Instant now = clock.instant();
        int changed = usage.reserve(now.atZone(clock.getZone()).toLocalDate(), rows, now, DAILY_LIMIT);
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
