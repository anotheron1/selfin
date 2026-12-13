package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * П3 спринта 9, решение 83 (ANO-267): запись из «+» и бронь. Подсказка — {@code GET /events/booking-match}, привязка и
 * отвязка из карточки — {@code PUT /events/{id}/booking}. «Свободно» — через весь путь: ручки, сборщик входа и движок.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class BookingLinkIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;

    final LocalDate today = LocalDate.now();

    @BeforeEach
    void resetMoneyState() {
        jdbc.update("DELETE FROM fund_transactions");
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        jdbc.update("DELETE FROM target_funds");
        jdbc.update("DELETE FROM balance_checkpoints");
    }

    @Test
    @DisplayName("бронь впереди: запись из «+» её не гасит, подсказка её называет, привязка гасит — «Свободно» больше на сумму, один вычет")
    void bookingAhead_hintThenLink_freeCountsOnce() throws Exception {
        anchor(today.minusDays(1), "100000");
        String housing = expenseCategory(0);
        String rent = createPlan(today.plusDays(5), "40000", "HIGH", housing, "Аренда");
        BigDecimal planned = pocket();
        String fact = id(standaloneFact(housing, today, "40000", null).andExpect(status().isCreated()));
        BigDecimal twice = pocket();
        assertThat(planned.subtract(twice)).as("до привязки вычитаются и запись, и бронь").isEqualByComparingTo("40000");

        assertThat(ids(match(housing, today, "40000", null))).containsExactly(rent);

        JsonNode linked = json(link(fact, rent).andExpect(status().isOk()));
        assertThat(linked.get("parentEventId").asText()).isEqualTo(rent);
        assertThat(linked.get("parentPlanPriority").asText()).isEqualTo("HIGH");
        assertThat(linked.get("priority").asText()).as("вид записи к плану — от плана (решение 51)").isEqualTo("HIGH");
        assertThat(pocket()).as("бронь погашена записью: вычет один").isEqualByComparingTo(planned);
        assertThat(planStatus(rent)).isEqualTo("EXECUTED");
        assertThat(ids(match(housing, today, "40000", null))).as("погашенная бронь больше не подсказывается").isEmpty();
    }

    @Test
    @DisplayName("просроченная бронь после сверки: привязка снимает её удержание")
    void overdueBooking_linkReleasesReserve() throws Exception {
        anchor(today.minusDays(10), "100000");
        String housing = expenseCategory(0);
        String rent = createPlan(today.minusDays(3), "40000", "HIGH", housing, "Аренда");
        String fact = id(standaloneFact(housing, today, "40000", "аренда").andExpect(status().isCreated()));
        BigDecimal twice = pocket();

        assertThat(ids(match(housing, today, "40000", "аренда"))).containsExactly(rent);
        link(fact, rent).andExpect(status().isOk());

        assertThat(pocket().subtract(twice)).isEqualByComparingTo("40000");
    }

    @Test
    @DisplayName("отвязать — запись снова без брони, бронь держит сумму; перепривязать — снова один вычет")
    void unlinkAndRelink() throws Exception {
        anchor(today.minusDays(1), "100000");
        String housing = expenseCategory(0);
        String rent = createPlan(today.plusDays(5), "40000", "HIGH", housing, "Аренда");
        String fact = id(standaloneFact(housing, today, "40000", null).andExpect(status().isCreated()));
        BigDecimal twice = pocket();
        link(fact, rent).andExpect(status().isOk());
        BigDecimal once = pocket();

        JsonNode unlinked = json(link(fact, null).andExpect(status().isOk()));
        assertThat(unlinked.get("parentEventId").isNull()).isTrue();
        assertThat(pocket()).isEqualByComparingTo(twice);
        assertThat(planStatus(rent)).isEqualTo("PLANNED");

        link(fact, rent).andExpect(status().isOk());
        assertThat(pocket()).isEqualByComparingTo(once);

        // Ревью Gemini: бронь удалена вместе с серией, запись осталась при ней — «отвязать» её всё равно отвязывает.
        jdbc.update("UPDATE financial_events SET is_deleted = true WHERE id = ?::uuid", rent);
        assertThat(json(link(fact, null).andExpect(status().isOk())).get("parentEventId").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT parent_event_id FROM financial_events WHERE id = ?::uuid", String.class, fact))
                .isNull();
    }

    @Test
    @DisplayName("запись у ожидания уходит к брони: категория — брони, ожиданию сумма возвращается")
    void fromExpectationToBooking() throws Exception {
        String products = expenseCategory(1);
        String housing = expenseCategory(0);
        createPlan(today, "6000", "MEDIUM", products, "Продукты");
        String rent = createPlan(today.plusDays(2), "1200", "HIGH", housing, "Аренда");
        JsonNode fact = json(standaloneFact(products, today, "1200", "аренда", "MEDIUM").andExpect(status().isCreated()));
        assertThat(fact.get("parentEventId").isNull()).as("встала к ожиданию").isFalse();
        assertThat(ids(match(products, today, "1200", "аренда"))).as("название и сумма").containsExactly(rent);

        JsonNode linked = json(link(fact.get("id").asText(), rent).andExpect(status().isOk()));

        assertThat(linked.get("categoryId").asText()).isEqualTo(housing);
        assertThat(linked.get("priority").asText()).as("вид — от брони (решение 51)").isEqualTo("HIGH");
        assertThat(new BigDecimal(json(preview(products, today).andExpect(status().isOk())).get("recorded").asText()))
                .as("у ожидания записей больше нет").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("подсказки нет, когда совпала только категория")
    void categoryOnly_noHint() throws Exception {
        String housing = expenseCategory(0);
        createPlan(today.plusDays(5), "40000", "HIGH", housing, "Аренда");
        assertThat(ids(match(housing, today, "1500", "лампочки"))).isEmpty();
    }

    @Test
    @DisplayName("к ожиданию и к доходу не привязать; запись «частями» и перевод в копилку — тоже; нет строки — 404")
    void refusals() throws Exception {
        anchor(today.minusDays(1), "100000"); // перевод в копилку — из денег на основной
        String housing = expenseCategory(0);
        String fact = id(standaloneFact(housing, today, "1000", null).andExpect(status().isCreated()));
        String expectation = createPlan(today, "6000", "MEDIUM", housing, "Продукты");
        link(fact, expectation).andExpect(status().isBadRequest());

        String salary = id(mockMvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"date": "%s", "categoryId": "%s", "type": "INCOME", "plannedAmount": 1000,
                                 "priority": "HIGH", "description": "Зарплата"}
                                """.formatted(today, incomeCategory())))
                .andExpect(status().isOk()));
        link(fact, salary).andExpect(status().isBadRequest());
        // Ревью П3: доход «Получено» не отвязать — подсказкой обратно не привязать, и доход считался бы дважды.
        String received = id(mockMvc.perform(post("/api/v1/events/{id}/facts", salary)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"%s\", \"factAmount\": 1000}".formatted(today)))
                .andExpect(status().isOk()));
        link(received, null).andExpect(status().isBadRequest());
        assertThat(planStatus(salary)).isEqualTo("EXECUTED");

        String rent = createPlan(today, "1000", "HIGH", housing, "Аренда");
        String onCredit = id(mockMvc.perform(post("/api/v1/events/facts").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"date": "%s", "categoryId": "%s", "type": "EXPENSE", "factAmount": 1000, "onCredit": true}
                                """.formatted(today, housing)))
                .andExpect(status().isCreated()));
        link(onCredit, rent).andExpect(status().isBadRequest());

        String fund = jdbc.queryForObject("SELECT gen_random_uuid()::text", String.class);
        jdbc.update("""
                INSERT INTO target_funds (id, name, target_amount, current_balance, status, purchase_type, is_deleted, created_at)
                VALUES (?::uuid, 'Отпуск', 1000000, 0, 'FUNDING', 'SAVINGS', false, now())
                """, fund);
        mockMvc.perform(post("/api/v1/funds/{id}/transfer", fund).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\": 1000}"))
                .andExpect(status().isOk());
        String transfer = jdbc.queryForObject("SELECT id::text FROM financial_events WHERE type = 'FUND_TRANSFER'"
                + " AND event_kind = 'FACT'", String.class);
        link(transfer, rent).andExpect(status().isBadRequest());

        // Отменённую и старую строку с суммой факта resettlePlan не пересчитывает — запись к ней не встаёт.
        String cancelled = createPlan(today, "1000", "HIGH", housing, "Аренда гаража");
        jdbc.update("UPDATE financial_events SET status = 'CANCELLED' WHERE id = ?::uuid", cancelled);
        link(fact, cancelled).andExpect(status().isBadRequest());
        String legacy = createPlan(today, "1000", "HIGH", housing, "Аренда склада");
        jdbc.update("UPDATE financial_events SET fact_amount = 1000 WHERE id = ?::uuid", legacy);
        link(fact, legacy).andExpect(status().isBadRequest());

        link(fact, UUID.randomUUID().toString()).andExpect(status().isNotFound());
        link(UUID.randomUUID().toString(), rent).andExpect(status().isNotFound());
        link(rent, rent).andExpect(status().isNotFound()); // строка плана — не запись
        assertThat(planStatus(rent)).isEqualTo("PLANNED");
    }

    // ── оснастка ─────────────────────────────────────────────────────────────

    ResultActions link(String factId, String planId) throws Exception {
        return mockMvc.perform(put("/api/v1/events/{id}/booking", factId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(planId == null ? "{\"planId\": null}" : "{\"planId\": \"" + planId + "\"}"));
    }

    ResultActions match(String categoryId, LocalDate date, String amount, String description) throws Exception {
        var req = get("/api/v1/events/booking-match").param("categoryId", categoryId).param("date", date.toString())
                .param("type", "EXPENSE").param("amount", amount);
        if (description != null) req.param("description", description);
        return mockMvc.perform(req).andExpect(status().isOk());
    }

    ResultActions preview(String categoryId, LocalDate date) throws Exception {
        return mockMvc.perform(get("/api/v1/events/fact-preview")
                .param("categoryId", categoryId).param("date", date.toString())
                .param("type", "EXPENSE").param("priority", "MEDIUM"));
    }

    List<String> ids(ResultActions r) throws Exception {
        List<String> out = new ArrayList<>();
        json(r).forEach(n -> out.add(n.get("id").asText()));
        return out;
    }

    String createPlan(LocalDate date, String amount, String priority, String categoryId, String name) throws Exception {
        return id(mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"date": "%s", "categoryId": "%s", "type": "EXPENSE",
                                 "plannedAmount": %s, "priority": "%s", "description": "%s"}
                                """.formatted(date, categoryId, amount, priority, name)))
                .andExpect(status().isOk()));
    }

    ResultActions standaloneFact(String categoryId, LocalDate date, String amount, String description) throws Exception {
        return standaloneFact(categoryId, date, amount, description, "HIGH");
    }

    ResultActions standaloneFact(String categoryId, LocalDate date, String amount, String description, String priority)
            throws Exception {
        return mockMvc.perform(post("/api/v1/events/facts")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"date": "%s", "categoryId": "%s", "type": "EXPENSE", "factAmount": %s, "priority": "%s"%s}
                        """.formatted(date, categoryId, amount, priority,
                        description == null ? "" : ", \"description\": \"" + description + "\"")));
    }

    String planStatus(String id) {
        return jdbc.queryForObject("SELECT status FROM financial_events WHERE id = ?::uuid", String.class, id);
    }

    String expenseCategory(int n) {
        return jdbc.queryForList("SELECT id::text FROM categories WHERE type = 'EXPENSE' AND is_deleted = false"
                + " AND system_kind IS NULL ORDER BY name", String.class).get(n);
    }

    String incomeCategory() {
        return jdbc.queryForList("SELECT id::text FROM categories WHERE type = 'INCOME' AND is_deleted = false"
                + " AND system_kind IS NULL ORDER BY name", String.class).get(0);
    }

    void anchor(LocalDate date, String amount) throws Exception {
        mockMvc.perform(post("/api/v1/balance-checkpoints")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + date + "\", \"amount\": " + amount + "}"))
                .andExpect(status().isCreated());
    }

    String id(ResultActions r) throws Exception {
        return json(r).get("id").asText();
    }

    JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString());
    }

    BigDecimal pocket() throws Exception {
        return new BigDecimal(json(mockMvc.perform(get("/api/v1/pocket")).andExpect(status().isOk()))
                .get("pocket").asText());
    }
}
