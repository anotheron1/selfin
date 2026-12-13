package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Долг с привязанной бронью и ставкой (V45; разбор s6-mortgage-capital, вариант В): тает на тело платежей — на
 * «Капитале» до сегодня и на «На годы вперёд» дальше. Меряется через API, как видит экран.
 *
 * <p>Долг 5 000 000 под 6 %, платёж 29 978: в первом месяце проценты 25 000, тело 4 978; во втором — проценты
 * 24 975,11, тело 5 002,89; в третьем — проценты 24 950,10, тело 5 027,90.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class DebtPaymentLinkIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;

    private final LocalDate today = LocalDate.now();
    private final YearMonth current = YearMonth.from(today);

    @AfterEach
    void cleanDb() {
        jdbc.update("DELETE FROM capital_revaluations");
        jdbc.update("DELETE FROM capital_items");
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        jdbc.update("DELETE FROM balance_checkpoints");
    }

    @Test
    @DisplayName("V45: долг тает на тело внесённого платежа — строка долга и «должен» на «Капитале»")
    void debtMovesByPaidPrincipal_upToToday() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID debt = debt(5_000_000, today.minusDays(10));
        fact(UUID.fromString(plan.get("id").asText()), 29_978);

        setPayment(debt, plan.get("recurringRuleId").asText(), "6");

        assertThat(dec(getJson("/api/v1/capital/items/" + debt), "currentValue")).isEqualByComparingTo("4995022");
        assertThat(dec(getJson("/api/v1/capital/summary"), "liabilitiesTotal")).isEqualByComparingTo("4995022");
    }

    @Test
    @DisplayName("V45: без ставки привязанный долг стоит, как раньше")
    void withoutRate_debtStays() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID debt = debt(5_000_000, today.minusDays(10));
        fact(UUID.fromString(plan.get("id").asText()), 29_978);

        setPayment(debt, plan.get("recurringRuleId").asText(), null);

        assertThat(dec(getJson("/api/v1/capital/items/" + debt), "currentValue")).isEqualByComparingTo("5000000");
    }

    @Test
    @DisplayName("V45: вперёд долг тает на тело плановых платежей, капитал падает только на проценты")
    void futureDebtAndCapital_followPrincipal() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID debt = debt(5_000_000, today.minusDays(10));
        fact(UUID.fromString(plan.get("id").asText()), 29_978);
        setPayment(debt, plan.get("recurringRuleId").asText(), "6");

        JsonNode strategy = getJson("/api/v1/strategy/timeline?horizonMonths=12");
        JsonNode m1 = point(strategy, current.plusMonths(1));
        JsonNode m2 = point(strategy, current.plusMonths(2));

        assertThat(dec(point(strategy, current), "liabilities")).as("сегодня — как на «Капитале»")
                .isEqualByComparingTo("4995022");
        assertThat(dec(m1, "liabilities")).isEqualByComparingTo("4990019.11");
        assertThat(dec(m2, "liabilities")).isEqualByComparingTo("4984991.21");
        assertThat(dec(m2, "capital").subtract(dec(m1, "capital")))
                .as("с карт ушёл платёж, капиталом осталось тело 5 027,90")
                .isEqualByComparingTo(dec(m2, "balance").subtract(dec(m1, "balance")).add(new BigDecimal("5027.90")));
    }

    @Test
    @DisplayName("V45: привязать можно только к долгу и только бронь расхода; брони — в списке с именем и суммой")
    void payment_validationAndOptions() throws Exception {
        JsonNode plan = mortgageSeries(29_978);
        String rule = plan.get("recurringRuleId").asText();
        String expectation = series(40_000, "MEDIUM", "Продукты IT").get("recurringRuleId").asText();
        UUID asset = item("ASSET", "Квартира IT", 9_000_000, today);
        UUID debt = debt(5_000_000, today);

        mockMvc.perform(put("/api/v1/capital/items/{id}/payment", asset)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("ruleId", rule, "rate", 6))))
                .andExpect(status().isBadRequest());
        // К ожиданию встаёт любая трата его категории — в тело долга она уйти не должна.
        mockMvc.perform(put("/api/v1/capital/items/{id}/payment", debt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("ruleId", expectation, "rate", 6))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/v1/capital/items/{id}/payment", debt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("ruleId", rule, "rate", new BigDecimal("6.125")))))
                .andExpect(status().isBadRequest());

        JsonNode options = getJson("/api/v1/capital/payment-options");
        assertThat(options).hasSize(1);
        assertThat(options.get(0).get("ruleId").asText()).isEqualTo(rule);
        assertThat(options.get(0).get("name").asText()).isEqualTo("Ипотека IT");
        assertThat(dec(options.get(0), "amount")).isEqualByComparingTo("29978");
    }

    // ── API, как им пользуется фронт ────────────────────────────────────────

    /** Бронь с повтором с сегодняшнего дня: первая строка — сегодня, к ней пишется факт. */
    private JsonNode mortgageSeries(long amount) throws Exception {
        return series(amount, "HIGH", "Ипотека IT");
    }

    private JsonNode series(long amount, String priority, String description) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of(
                "date", today.toString(), "categoryId", categoryId("EXPENSE"), "type", "EXPENSE",
                "plannedAmount", amount, "priority", priority, "description", description));
        body.put("recurring", Map.of("frequency", "MONTHLY", "dayOfMonth", today.getDayOfMonth(),
                "startDate", today.toString()));
        String json = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(json);
    }

    private UUID debt(long value, LocalDate valuedAt) throws Exception {
        return item("LIABILITY", "Ипотека", value, valuedAt);
    }

    private UUID item(String kind, String name, long value, LocalDate valuedAt) throws Exception {
        String json = mockMvc.perform(post("/api/v1/capital/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("kind", kind, "name", name,
                                "initialValue", value, "initialValuedAt", valuedAt.toString()))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(json).get("id").asText());
    }

    private void setPayment(UUID debt, String ruleId, String rate) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("ruleId", ruleId);
        body.put("rate", rate == null ? null : new BigDecimal(rate));
        mockMvc.perform(put("/api/v1/capital/items/{id}/payment", debt)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private void checkpoint(LocalDate date, long amount) throws Exception {
        mockMvc.perform(post("/api/v1/balance-checkpoints")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("date", date.toString(), "amount", amount))))
                .andExpect(status().isCreated());
    }

    private void fact(UUID planId, long amount) throws Exception {
        mockMvc.perform(post("/api/v1/events/{id}/facts", planId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("date", today.toString(), "factAmount", amount))))
                .andExpect(status().isOk());
    }

    private JsonNode getJson(String url) throws Exception {
        String json = mockMvc.perform(get(url))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(json);
    }

    private String categoryId(String type) throws Exception {
        for (JsonNode c : getJson("/api/v1/categories")) {
            if (type.equals(c.get("type").asText())) return c.get("id").asText();
        }
        throw new AssertionError("нет категории типа " + type);
    }

    private static JsonNode point(JsonNode timeline, YearMonth m) {
        for (JsonNode p : timeline.get("points")) {
            if (m.toString().equals(p.get("yearMonth").asText())) return p;
        }
        throw new AssertionError("нет точки " + m);
    }

    private static BigDecimal dec(JsonNode node, String field) {
        return node.get(field).decimalValue();
    }
}
