package ru.selfin.backend;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * П4 (решение 84, ANO-266): пропуски, сделанные до {@code V47}, миграция помечает датой правила.
 *
 * <p>Своим прогоном не проверить: на базе Testcontainers {@code V47} наступает на пустых таблицах. Поэтому столбец
 * снимается, строки заводятся, и исполняется <b>сам файл миграции</b> — как в {@code CreditPaymentBookingMigrationIT}.
 */
@SpringBootTest
@Testcontainers
class SeriesMemoryMigrationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired JdbcTemplate jdbc;

    private String category;

    @AfterEach
    void cleanDb() {
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        if (category != null) jdbc.update("DELETE FROM categories WHERE id = ?::uuid", category);
    }

    @Test
    @DisplayName("снятая строка живой серии в пустом периоде — пропуск; снятая перестройкой, после конца серии, у удалённой серии — нет")
    void skippedRowsBeforeMigration_getRuleDate() {
        category = uuid();
        jdbc.update("INSERT INTO categories (id, name, type, is_deleted) VALUES (?::uuid, 'Аренда', 'EXPENSE', FALSE)", category);
        String monthly = rule("MONTHLY", 10, null, null, "2026-10-10", "2027-01-31", false);
        event(monthly, "2026-10-10", false);
        String skipped = event(monthly, "2026-11-10", true);
        String regenerated = event(monthly, "2026-12-10", true);       // перестройка сменила число: в декабре — 15-е
        event(monthly, "2026-12-15", false);
        String afterEnd = event(monthly, "2027-02-10", true);          // «Закончить серию»: снята за концом

        String weekly = rule("WEEKLY", 2, null, 3, "2026-12-02", null, false);
        String sameWeek = event(weekly, "2026-12-02", true);           // ср, а живая — пт той же недели
        event(weekly, "2026-12-04", false);
        String weekSkipped = event(weekly, "2026-12-09", true);

        String yearly = rule("YEARLY", 15, 5, null, "2026-03-15", null, false);
        String sameYear = event(yearly, "2027-03-15", true);           // март снят, живая — май того же года
        event(yearly, "2027-05-15", false);

        // «Удалить серию» целиком: открытые строки сняты, конец — по последней оплаченной, снятая лежит в сроке.
        String retired = rule("MONTHLY", 10, null, null, "2026-10-10", "2026-11-10", true);
        String ofRetired = event(retired, "2026-10-10", true);
        event(retired, "2026-11-10", false);

        applyMigration();

        assertThat(ruleDate(skipped)).isEqualTo(LocalDate.of(2026, 11, 10));
        assertThat(ruleDate(weekSkipped)).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(ruleDate(regenerated)).isNull();
        assertThat(ruleDate(afterEnd)).isNull();
        assertThat(ruleDate(sameWeek)).isNull();
        assertThat(ruleDate(sameYear)).isNull();
        assertThat(ruleDate(ofRetired)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM financial_events WHERE NOT is_deleted AND rule_date IS NOT NULL",
                Integer.class)).as("живые строки миграция не трогает").isZero();
    }

    private void applyMigration() {
        jdbc.execute("ALTER TABLE financial_events DROP COLUMN rule_date");
        try {
            jdbc.execute(new String(new ClassPathResource("db/migration/V47__series_remembers_own_rows.sql")
                    .getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String uuid() {
        return jdbc.queryForObject("SELECT gen_random_uuid()::text", String.class);
    }

    private String rule(String frequency, int day, Integer month, Integer dow, String start, String end, boolean deleted) {
        String id = uuid();
        jdbc.update("""
                INSERT INTO recurring_rule (id, category_id, event_type, planned_amount, priority, frequency,
                                            day_of_month, month_of_year, day_of_week, start_date, end_date, is_deleted, created_at)
                VALUES (?::uuid, ?::uuid, 'EXPENSE', 2300, 'HIGH', ?, ?, ?, ?, ?::date, ?::date, ?, now())
                """, id, category, frequency, day, month, dow, start, end, deleted);
        return id;
    }

    private String event(String ruleId, String date, boolean deleted) {
        String id = uuid();
        jdbc.update("""
                INSERT INTO financial_events (id, date, category_id, type, planned_amount, status, is_deleted,
                                              created_at, priority, event_kind, recurring_rule_id)
                VALUES (?::uuid, ?::date, ?::uuid, 'EXPENSE', 2300, 'PLANNED', ?, now(), 'HIGH', 'PLAN', ?::uuid)
                """, id, date, category, deleted, ruleId);
        return id;
    }

    private LocalDate ruleDate(String eventId) {
        return jdbc.queryForObject("SELECT rule_date FROM financial_events WHERE id = ?::uuid", LocalDate.class, eventId);
    }
}
