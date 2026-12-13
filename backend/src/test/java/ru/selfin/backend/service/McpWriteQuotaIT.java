package ru.selfin.backend.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
class McpWriteQuotaIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource applicationDataSource;
    @Autowired McpWriteQuota quota;
    @Autowired PlatformTransactionManager manager;
    @Autowired Clock clock;

    private final UUID owner = OwnerService.SYNTHETIC_OWNER;

    @BeforeEach
    void seed() {
        OwnerContext.set(owner);
        try {
            jdbc.update("DELETE FROM mcp_write_usage");
            var now = clock.instant();
            jdbc.update("""
                    INSERT INTO mcp_write_usage (user_id, usage_day, row_count, updated_at)
                    VALUES (?, ?, 299, ?)
                    """, owner, now.atZone(clock.getZone()).toLocalDate(), Timestamp.from(now));
        } finally {
            OwnerContext.set(null);
        }
    }

    @AfterEach
    void clearContext() {
        OwnerContext.set(null);
        SecurityContextHolder.clearContext();
    }

    @Test
    void staleSerializableWriterAndReadCommittedWriterCannotExceedLimit() throws Exception {
        var staleSnapshot = new CountDownLatch(1);
        var legacyCommitted = new CountDownLatch(1);
        var serializationRetries = new AtomicInteger();
        var appJdbc = new JdbcTemplate(applicationDataSource);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var stale = pool.submit(() -> remote(() -> {
                for (int attempt = 0; attempt < 4; attempt++) {
                    var tx = transaction(TransactionDefinition.ISOLATION_SERIALIZABLE);
                    try {
                        int currentAttempt = attempt;
                        tx.executeWithoutResult(status -> {
                            if (currentAttempt == 0) {
                                var day = clock.instant().atZone(clock.getZone()).toLocalDate();
                                appJdbc.queryForObject("""
                                        SELECT row_count FROM mcp_write_usage
                                        WHERE user_id = ? AND usage_day = ?
                                        """, Integer.class, owner, day);
                                staleSnapshot.countDown();
                                await(legacyCommitted);
                                assertThat(appJdbc.queryForObject("""
                                        SELECT row_count FROM mcp_write_usage
                                        WHERE user_id = ? AND usage_day = ?
                                        """, Integer.class, owner, day)).isEqualTo(299);
                            }
                            quota.record(1);
                        });
                        return "saved";
                    } catch (RuntimeException e) {
                        if (sqlState(e).equals("40001")) {
                            serializationRetries.incrementAndGet();
                            continue;
                        }
                        if (e instanceof McpWriteQuota.Exceeded) return "quota";
                        throw e;
                    }
                }
                throw new IllegalStateException("serializable writer did not settle");
            }));
            var legacy = pool.submit(() -> remote(() -> {
                await(staleSnapshot);
                try {
                    transaction(TransactionDefinition.ISOLATION_READ_COMMITTED)
                            .executeWithoutResult(status -> quota.record(1));
                } finally {
                    legacyCommitted.countDown();
                }
                return "saved";
            }));

            assertThat(legacy.get(30, TimeUnit.SECONDS)).isEqualTo("saved");
            assertThat(stale.get(30, TimeUnit.SECONDS)).isEqualTo("quota");
        }

        OwnerContext.set(owner);
        var day = clock.instant().atZone(clock.getZone()).toLocalDate();
        assertThat(jdbc.queryForObject("""
                SELECT row_count FROM mcp_write_usage
                WHERE user_id = ? AND usage_day = ?
                """, Integer.class, owner, day)).isEqualTo(300);
        assertThat(serializationRetries.get()).isBetween(0, 1);
    }

    private TransactionTemplate transaction(int isolation) {
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(isolation);
        return tx;
    }

    private <T> T remote(Callable<T> action) throws Exception {
        OwnerContext.set(owner);
        var jwt = Jwt.withTokenValue("test")
                .header("alg", "none")
                .subject("user")
                .claim("azp", "selfin-mcp")
                .build();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new JwtAuthenticationToken(jwt));
        SecurityContextHolder.setContext(context);
        try {
            return action.call();
        } finally {
            SecurityContextHolder.clearContext();
            OwnerContext.set(null);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("concurrent quota test timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String sqlState(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof SQLException sql && sql.getSQLState() != null) return sql.getSQLState();
        }
        return "";
    }
}
