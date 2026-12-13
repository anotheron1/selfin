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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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

    // ── П2 (решение 82): платёж закрыт обновлением остатка основной, без «Оплачено» ─────────────────────────

    @Test
    @DisplayName("П2: прошедшую бронь сняло обновление остатка — «Свободно» её больше не держит, и долг тает на её тело")
    void bookingClosedByBalanceUpdate_paysPrincipal() throws Exception {
        UUID plan = mortgageDueYesterday();

        assertThat(heldByPocket()).contains(plan.toString());
        assertThat(debtNow()).as("бронь в резерве — долг стоит").isEqualByComparingTo("5000000");

        checkpoint(today, 400_000);

        assertThat(heldByPocket()).doesNotContain(plan.toString());
        assertThat(debtNow()).isEqualByComparingTo("4995022");
        assertThat(dec(getJson("/api/v1/capital/summary"), "liabilitiesTotal")).isEqualByComparingTo("4995022");
    }

    @Test
    @DisplayName("П2: записана часть, остальное закрыло обновление — платёж один; дозаписали остаток — он же")
    void recordedAndUpdated_paidOnce() throws Exception {
        UUID plan = mortgageDueYesterday();

        fact(plan, 10_000, today.minusDays(1));
        checkpoint(today, 400_000);
        assertThat(debtNow()).as("10 000 записью и 19 978 обновлением").isEqualByComparingTo("4995022");

        fact(plan, 19_978, today.minusDays(1));
        assertThat(debtNow()).as("записано всё").isEqualByComparingTo("4995022");
    }

    @Test
    @DisplayName("П2: отменённая, удалённая бронь и ожидание долг не гасят")
    void notABooking_paysNothing() throws Exception {
        UUID plan = mortgageDueYesterday();
        checkpoint(today, 400_000);

        jdbc.update("UPDATE financial_events SET status = 'CANCELLED' WHERE id = ?", plan);
        assertThat(debtNow()).as("отменена").isEqualByComparingTo("5000000");

        jdbc.update("UPDATE financial_events SET status = 'PLANNED', priority = 'MEDIUM' WHERE id = ?", plan);
        assertThat(debtNow()).as("ожидание").isEqualByComparingTo("5000000");

        jdbc.update("UPDATE financial_events SET priority = 'HIGH' WHERE id = ?", plan);
        assertThat(debtNow()).as("снова бронь").isEqualByComparingTo("4995022");

        mockMvc.perform(delete("/api/v1/events/{id}", plan)).andExpect(status().isNoContent());
        assertThat(debtNow()).as("удалена").isEqualByComparingTo("5000000");
    }

    @Test
    @DisplayName("П2: обновление другого счёта бронь не снимает — ни в «Свободно», ни с долга")
    void otherCardUpdated_paysNothing() throws Exception {
        UUID plan = mortgageDueYesterday();
        String json = mockMvc.perform(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Накопительный IT\",\"purpose\":\"SAVINGS\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID card = UUID.fromString(objectMapper.readTree(json).get("id").asText());
        try {
            mockMvc.perform(post("/api/v1/balance-checkpoints").contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("date", today.toString(), "amount", 400_000,
                                    "accountId", card.toString()))))
                    .andExpect(status().isCreated());

            assertThat(heldByPocket()).contains(plan.toString());
            assertThat(debtNow()).isEqualByComparingTo("5000000");
        } finally {
            jdbc.update("DELETE FROM balance_checkpoints WHERE account_id = ?", card);
            jdbc.update("DELETE FROM accounts WHERE id = ?", card);
        }
    }

    @Test
    @DisplayName("П2: прошлая точка графика — по обновлению на ту дату: сегодняшнее прошлое не переписывает")
    void pastPoint_byUpdateOfThatDate() throws Exception {
        LocalDate end = current.minusMonths(1).atEndOfMonth();
        checkpoint(end.minusDays(20), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = ?", end.minusDays(5), UUID.fromString(plan.get("id").asText()));
        setPayment(debt(5_000_000, end.minusDays(10)), plan.get("recurringRuleId").asText(), "6");

        checkpoint(today, 400_000);
        assertThat(liabilitiesAt(end)).as("к концу того месяца бронь ещё держалась").isEqualByComparingTo("5000000");
        assertThat(liabilitiesAt(today)).isEqualByComparingTo("4995022");

        checkpoint(end.minusDays(2), 450_000);
        assertThat(liabilitiesAt(end)).as("обновили в том же месяце").isEqualByComparingTo("4995022");
    }

    @Test
    @DisplayName("П2: бронь сегодня, остаток обновлён сегодня — сегодня долг стоит, вперёд её тело уходит один раз")
    void bookingToday_updatedToday_noSeam() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        setPayment(debt(5_000_000, today.minusDays(10)), plan.get("recurringRuleId").asText(), "6");
        checkpoint(today, 400_000);

        JsonNode strategy = getJson("/api/v1/strategy/timeline?horizonMonths=12");

        assertThat(debtNow()).isEqualByComparingTo("5000000");
        assertThat(dec(point(strategy, current), "liabilities")).isEqualByComparingTo("5000000");
        assertThat(dec(point(strategy, current.plusMonths(1)), "liabilities"))
                .as("сегодняшний платёж и следующий — по разу").isEqualByComparingTo("4990019.11");
    }

    @Test
    @DisplayName("П2: платёж закрыт обновлением — вперёд долг тает от уже уменьшенного")
    void closedByUpdate_thenForward() throws Exception {
        mortgageDueYesterday();
        checkpoint(today, 400_000);

        JsonNode strategy = getJson("/api/v1/strategy/timeline?horizonMonths=12");

        assertThat(dec(point(strategy, current), "liabilities")).isEqualByComparingTo("4995022");
        assertThat(dec(point(strategy, current.plusMonths(1)), "liabilities")).isEqualByComparingTo("4990019.11");
    }

    /**
     * Платёж прошлого месяца не записан, остаток с тех пор не обновлялся — бронь держит «Свободно». Вперёд она гасит
     * тело своим месяцем (4 978), сегодняшний платёж — своим (5 002,89); обновили остаток — линия та же.
     */
    @Test
    @DisplayName("Долг вперёд: бронь прошлого месяца — своим месяцем; обновление остатка линию не двигает")
    void overdueBookingOfLastMonth_forwardLineStable() throws Exception {
        checkpoint(today.minusDays(70), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        LocalDate lastMonthEnd = current.minusMonths(1).atEndOfMonth();
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = (SELECT id FROM financial_events "
                + "WHERE recurring_rule_id = ? AND date > ? ORDER BY date LIMIT 1)",
                lastMonthEnd, UUID.fromString(plan.get("recurringRuleId").asText()), today);
        setPayment(debt(5_000_000, lastMonthEnd.minusDays(10)), plan.get("recurringRuleId").asText(), "6");

        assertThat(dec(point(getJson("/api/v1/strategy/timeline?horizonMonths=12"), current.plusMonths(1)), "liabilities"))
                .isEqualByComparingTo("4990019.11");

        checkpoint(today, 400_000);

        assertThat(debtNow()).isEqualByComparingTo("4995022");
        assertThat(dec(point(getJson("/api/v1/strategy/timeline?horizonMonths=12"), current.plusMonths(1)), "liabilities"))
                .isEqualByComparingTo("4990019.11");
    }

    /** То же, но платёж прошлого месяца записали сегодня: он гасит своим месяцем — линия та же. */
    @Test
    @DisplayName("Долг вперёд: бронь прошлого месяца, записанная сегодня, — своим месяцем; линия не двигается")
    void overdueBookingOfLastMonth_recordedToday_forwardLineStable() throws Exception {
        checkpoint(today.minusDays(70), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        LocalDate lastMonthEnd = current.minusMonths(1).atEndOfMonth();
        UUID overdue = UUID.fromString(jdbc.queryForObject("UPDATE financial_events SET date = ? WHERE id = (SELECT id "
                + "FROM financial_events WHERE recurring_rule_id = ? AND date > ? ORDER BY date LIMIT 1) RETURNING id",
                String.class, lastMonthEnd, UUID.fromString(plan.get("recurringRuleId").asText()), today));
        setPayment(debt(5_000_000, lastMonthEnd.minusDays(10)), plan.get("recurringRuleId").asText(), "6");

        fact(overdue, 29_978);

        assertThat(debtNow()).isEqualByComparingTo("4995022");
        assertThat(dec(point(getJson("/api/v1/strategy/timeline?horizonMonths=12"), current.plusMonths(1)), "liabilities"))
                .isEqualByComparingTo("4990019.11");
    }

    /** Платёж в день оценки уже в ней — и записанный позже, той же бронью. */
    @Test
    @DisplayName("V45: бронь в день оценки, записанная позже, долг второй раз не гасит")
    void bookingOnValuationDay_recordedLater_alreadyInIt() throws Exception {
        UUID plan = mortgageDueYesterday();
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = ?", today.minusDays(10), plan);

        fact(plan, 29_978);

        assertThat(debtNow()).isEqualByComparingTo("5000000");
    }

    /**
     * Досрочка (решение 82): записал платёж раньше даты брони — гасит сразу, записью; ввёл число банка — платёж уже
     * в оценке.
     */
    @Test
    @DisplayName("V45: платёж записан раньше брони — гасит сразу; потом «Переоценить» — долг по оценке")
    void earlyRecorded_thenRevalued_alreadyInIt() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID debt = debt(5_000_000, today.minusDays(10));
        setPayment(debt, plan.get("recurringRuleId").asText(), "6");
        UUID ahead = UUID.fromString(plan.get("id").asText());
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = ?", today.plusDays(10), ahead);
        fact(ahead, 29_978);
        assertThat(debtNow()).isEqualByComparingTo("4995022");

        mockMvc.perform(post("/api/v1/capital/items/{id}/revaluations", debt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("value", 4_990_000, "valuedAt", today.toString()))))
                .andExpect(status().is2xxSuccessful());

        assertThat(debtNow()).isEqualByComparingTo("4990000");
    }

    @Test
    @DisplayName("V45: досрочка уже в оценке — и когда рядом другой долг, оценённый раньше")
    void earlyRecorded_thenRevalued_otherDebtValuedEarlier() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID debt = debt(5_000_000, today.minusDays(10));
        setPayment(debt, plan.get("recurringRuleId").asText(), "6");
        UUID other = item("LIABILITY", "Кредит", 300_000, today.minusDays(20));
        setPayment(other, series(10_000, "HIGH", "Кредит IT").get("recurringRuleId").asText(), "12");
        UUID ahead = UUID.fromString(plan.get("id").asText());
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = ?", today.plusDays(10), ahead);
        fact(ahead, 29_978);
        assertThat(dec(getJson("/api/v1/capital/items/" + debt), "currentValue")).isEqualByComparingTo("4995022");

        mockMvc.perform(post("/api/v1/capital/items/{id}/revaluations", debt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("value", 4_990_000, "valuedAt", today.toString()))))
                .andExpect(status().is2xxSuccessful());

        assertThat(dec(getJson("/api/v1/capital/items/" + debt), "currentValue")).isEqualByComparingTo("4990000");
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

    /**
     * Долг 5 000 000 под 6 %, оценён 10 дней назад, и его бронь 29 978 вчерашним числом, не оплаченная; остаток основной
     * обновлён 40 дней назад. Серию задним числом завести нельзя — строку сдвигает база.
     */
    private UUID mortgageDueYesterday() throws Exception {
        checkpoint(today.minusDays(40), 500_000);
        JsonNode plan = mortgageSeries(29_978);
        UUID id = UUID.fromString(plan.get("id").asText());
        jdbc.update("UPDATE financial_events SET date = ? WHERE id = ?", today.minusDays(1), id);
        setPayment(debt(5_000_000, today.minusDays(10)), plan.get("recurringRuleId").asText(), "6");
        return id;
    }

    /** Единственный долг на «Капитале» — сколько сейчас. */
    private BigDecimal debtNow() throws Exception {
        return dec(getJson("/api/v1/capital/items?kind=LIABILITY").get(0), "currentValue");
    }

    /** «Должен» на точке графика капитала. */
    private BigDecimal liabilitiesAt(LocalDate date) throws Exception {
        for (JsonNode p : getJson("/api/v1/capital/trajectory?from=" + date + "&to=" + date).get("points")) {
            if (date.toString().equals(p.get("date").asText())) return dec(p, "liabilities");
        }
        throw new AssertionError("нет точки " + date);
    }

    /** Строки, которые держит «Свободно». */
    private List<String> heldByPocket() throws Exception {
        return getJson("/api/v1/pocket").get("upcoming").findValuesAsText("id");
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
        fact(planId, amount, today);
    }

    private void fact(UUID planId, long amount, LocalDate date) throws Exception {
        mockMvc.perform(post("/api/v1/events/{id}/facts", planId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("date", date.toString(), "factAmount", amount))))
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
