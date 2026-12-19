package ru.selfin.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.dto.pocket.PocketScope;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Сбой продления бессрочных серий не прячет их платежи (план спринта 9, раздел 5.1; спека
 * {@code 2026-12-18-recurring-extend-fallback-design.md}). Сбой — настоящий, базы: роли приложения запрещена вставка
 * в {@code financial_events}, и транзакция продления отменяется целиком.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class RecurringExtendFailureIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    /** Роль владельца таблиц (DataAsTableOwner): ею снимается и возвращается право вставки. */
    @Autowired JdbcTemplate jdbc;

    @Test
    void extendFailure_pocketCountsUnsavedOccurrences() throws Exception {
        String cat = om.readTree(mvc.perform(post("/api/v1/categories").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"IT-extend-fail\",\"type\":\"EXPENSE\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
        LocalDate first = LocalDate.now().plusDays(1);
        String eventId = om.readTree(mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"date":"%s","categoryId":"%s","type":"EXPENSE","plannedAmount":1000,"priority":"HIGH",
                         "description":"IT-weekly","recurring":{"frequency":"WEEKLY","startDate":"%s"}}
                        """.formatted(first, cat, first)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
        UUID rule = jdbc.queryForObject("SELECT recurring_rule_id FROM financial_events WHERE id = ?",
                UUID.class, UUID.fromString(eventId));
        LocalDate end = PocketScope.maxEnd(LocalDate.now());
        // Продление не удавалось два месяца: хвоста серии в базе нет.
        jdbc.update("UPDATE financial_events SET is_deleted = true WHERE recurring_rule_id = ? AND date >= ?",
                rule, end.minusMonths(2));
        int laid = liveRows(rule);

        BigDecimal failed;
        jdbc.execute("REVOKE INSERT ON financial_events FROM selfin_app");
        try {
            failed = pocketThrough(end);
        } finally {
            jdbc.execute("GRANT INSERT ON financial_events TO selfin_app");
        }
        assertThat(liveRows(rule)).as("сбой продления: строки в базу не легли").isEqualTo(laid);

        BigDecimal extended = pocketThrough(end);
        assertThat(liveRows(rule)).as("продление прошло").isGreaterThan(laid);
        assertThat(failed).as("сбой продления не прячет платежи серии").isEqualByComparingTo(extended);
    }

    private int liveRows(UUID rule) {
        return jdbc.queryForObject("SELECT count(*) FROM financial_events WHERE recurring_rule_id = ? AND NOT is_deleted",
                Integer.class, rule);
    }

    private BigDecimal pocketThrough(LocalDate end) throws Exception {
        return om.readTree(mvc.perform(get("/api/v1/pocket?scope=DATE:" + end))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("pocket").decimalValue();
    }
}
