package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.service.OwnerService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Срез 6, пп. 1–3 (решение 79, ANO-207): цель с суммой и сроком сама ставит взносы — плановый перевод в цель с повтором
 * до срока; правка пересчитывает взносы вперёд, выключение и удаление снимают; у цели с переводами шаг 2а своих
 * взносов не добавляет — «Свободно» уменьшается один раз.
 *
 * <p>Зарплата — повтор 25-го с сегодняшнего дня. «Свободно» — {@code GET /pocket}, как на экране.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class GoalContributionsIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @Autowired JdbcTemplate jdbc;

    final LocalDate today = LocalDate.now();
    /** Срок — 1-е число через восемь месяцев: зарплата 25-го в месяц срока позже него. */
    final LocalDate target = today.plusMonths(8).withDayOfMonth(1);
    final UUID me = OwnerService.SYNTHETIC_OWNER;

    @BeforeEach
    void reset() throws Exception {
        jdbc.update("DELETE FROM fund_transactions");
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        jdbc.update("DELETE FROM fund_account_links");
        jdbc.update("DELETE FROM target_funds");
        jdbc.update("DELETE FROM balance_checkpoints");
        jdbc.update("""
                INSERT INTO balance_checkpoints (id, date, amount, account_id, created_at)
                VALUES (gen_random_uuid(), CURRENT_DATE - 3, 500000, ?::uuid, now())""", mainCard());
    }

    private void salaryOn25th() throws Exception {
        String salary = jdbc.queryForObject(
                "SELECT id::text FROM categories WHERE user_id = ? AND name = 'Зарплата' AND NOT is_deleted", String.class, me);
        mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"date":"%s","categoryId":"%s","type":"INCOME","plannedAmount":100000,"description":"Зарплата",
                                 "recurring":{"frequency":"MONTHLY","dayOfMonth":25,"startDate":"%s"}}"""
                                .formatted(today, salary, today)))
                .andExpect(status().isOk());
    }

    /** Дни 25-го не раньше сегодня и не позже срока — ожидаемые дни взносов. */
    private List<LocalDate> the25ths(LocalDate until) {
        List<LocalDate> out = new ArrayList<>();
        for (YearMonth m = YearMonth.from(today); !m.atDay(25).isAfter(until); m = m.plusMonths(1)) {
            if (!m.atDay(25).isBefore(today)) out.add(m.atDay(25));
        }
        return out;
    }

    private ResultActions createGoal(String amount, LocalDate date, Boolean contributions) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("name", "Отпуск", "targetAmount", new BigDecimal(amount)));
        if (date != null) body.put("targetDate", date.toString());
        if (contributions != null) body.put("contributions", contributions);
        return mvc.perform(post("/api/v1/funds").contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body)));
    }

    private String goal(String amount, LocalDate date, Boolean contributions) throws Exception {
        return json(createGoal(amount, date, contributions).andExpect(status().isOk())).get("id").asText();
    }

    private void edit(String id, String amount, LocalDate date, Boolean contributions) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("name", "Отпуск", "targetAmount", new BigDecimal(amount)));
        if (date != null) body.put("targetDate", date.toString());
        if (contributions != null) body.put("contributions", contributions);
        mvc.perform(put("/api/v1/funds/" + id).contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    /** Живые взносы цели: плановые переводы в неё, по дате. */
    private List<Map<String, Object>> contributions(String fundId) {
        return jdbc.queryForList("""
                SELECT id::text AS id, date, planned_amount AS amount, status, recurring_rule_id::text AS rule
                FROM financial_events
                WHERE target_fund_id = ?::uuid AND type = 'FUND_TRANSFER' AND event_kind = 'PLAN' AND NOT is_deleted
                ORDER BY date""", fundId);
    }

    private static List<LocalDate> dates(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> ((java.sql.Date) r.get("date")).toLocalDate()).toList();
    }

    private static BigDecimal sum(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> (BigDecimal) r.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void pay(String planId, BigDecimal amount) throws Exception {
        mvc.perform(post("/api/v1/events/" + planId + "/facts").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"date":"%s","factAmount":%s}""".formatted(today, amount.toPlainString())))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("п. 1: новая цель с «ставить взносы» — перевод в цель с повтором 25-го до срока; копейки сходятся; "
            + "строка листа — те же числа")
    void create_schedulesSeriesToTarget() throws Exception {
        salaryOn25th();
        // 64 000,01 на 7 или 8 взносов поровну не делится: последний всегда добирает копейки.
        JsonNode preview = json(mvc.perform(get("/api/v1/funds/contributions/preview")
                .param("amount", "64000.01").param("targetDate", target.toString())).andExpect(status().isOk()));

        String id = goal("64000.01", target, true);

        List<Map<String, Object>> rows = contributions(id);
        List<LocalDate> expected = the25ths(target);
        assertThat(dates(rows)).isEqualTo(expected);
        assertThat(sum(rows)).isEqualByComparingTo("64000.01");
        assertThat((BigDecimal) rows.get(rows.size() - 1).get("amount")).as("копейки — у последнего")
                .isEqualByComparingTo(preview.get("lastAmount").decimalValue());
        assertThat(rows).extracting(r -> r.get("rule")).as("одна серия").containsOnly(rows.get(0).get("rule"));
        assertThat(jdbc.queryForObject("SELECT event_type FROM recurring_rule WHERE id = ?::uuid", String.class,
                rows.get(0).get("rule"))).isEqualTo("FUND_TRANSFER");
        assertThat(preview.get("count").asInt()).isEqualTo(expected.size());
        assertThat(preview.get("day").asInt()).isEqualTo(25);
        assertThat(preview.get("onIncomeDay").asBoolean()).isTrue();
        assertThat(preview.get("last").asText()).isEqualTo(expected.get(expected.size() - 1).toString());
        assertThat(preview.get("monthly").decimalValue()).isEqualByComparingTo((BigDecimal) rows.get(0).get("amount"));
    }

    @Test
    @DisplayName("доход сегодня — ближайший: взнос в его число, первый — сегодня, а не в число следующего дохода")
    void incomeToday_isTheNearest() throws Exception {
        String salary = jdbc.queryForObject(
                "SELECT id::text FROM categories WHERE user_id = ? AND name = 'Зарплата' AND NOT is_deleted", String.class, me);
        int otherDay = today.getDayOfMonth() == 15 ? 16 : 15;
        for (String body : List.of(
                """
                {"date":"%s","categoryId":"%s","type":"INCOME","plannedAmount":20000,"description":"Аванс"}"""
                        .formatted(today, salary),
                """
                {"date":"%s","categoryId":"%s","type":"INCOME","plannedAmount":100000,"description":"Зарплата",
                 "recurring":{"frequency":"MONTHLY","dayOfMonth":%d,"startDate":"%s"}}"""
                        .formatted(today.plusDays(1), salary, otherDay, today.plusDays(1)))) {
            mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        }

        JsonNode preview = json(mvc.perform(get("/api/v1/funds/contributions/preview")
                .param("amount", "64000").param("targetDate", target.toString())).andExpect(status().isOk()));

        assertThat(preview.get("day").asInt()).isEqualTo(today.getDayOfMonth());
        assertThat(preview.get("first").asText()).isEqualTo(today.toString());
    }

    @Test
    @DisplayName("строка листа новой цели на счёте: накопленное на счёте — в счёт цели")
    void preview_onAccount_countsAccountBalance() throws Exception {
        salaryOn25th();
        String deposit = json(mvc.perform(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Вклад","purpose":"SAVINGS","balance":100000}"""))
                .andExpect(status().isCreated())).get("id").asText();

        JsonNode onAccount = json(mvc.perform(get("/api/v1/funds/contributions/preview").param("amount", "164000")
                .param("targetDate", target.toString()).param("accountId", deposit)).andExpect(status().isOk()));
        JsonNode plain = json(mvc.perform(get("/api/v1/funds/contributions/preview").param("amount", "64000")
                .param("targetDate", target.toString())).andExpect(status().isOk()));

        assertThat(onAccount.get("monthly").decimalValue()).isEqualByComparingTo(plain.get("monthly").decimalValue());
    }

    @Test
    @DisplayName("п. 2: без срока — серии нет; «Поставить взносы» без срока — 400 словами; со сроком — серия")
    void noDate_noSeries_andScheduleEndpoint() throws Exception {
        salaryOn25th();
        String undated = goal("64000", null, true);
        assertThat(contributions(undated)).isEmpty();
        mvc.perform(post("/api/v1/funds/" + undated + "/contributions"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("без срока взносы не посчитать"));

        String dated = goal("64000", target, null);
        assertThat(contributions(dated)).isEmpty();
        mvc.perform(post("/api/v1/funds/" + dated + "/contributions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(the25ths(target).size()));
        assertThat(dates(contributions(dated))).isEqualTo(the25ths(target));
    }

    @Test
    @DisplayName("п. 2: копить нечего — накоплено всё — «Поставить взносы» отвечает «0 взносов», серии нет")
    void nothingLeft_noSeries() throws Exception {
        salaryOn25th();
        String id = goal("1000", target, null);
        mvc.perform(post("/api/v1/funds/" + id + "/transfer").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"amount":1000}"""))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/funds/" + id + "/contributions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));
        assertThat(contributions(id)).isEmpty();
    }

    @Test
    @DisplayName("Т3, Т4: взносы держит «Свободно»; «Оплачено» у взноса — на цели больше, «Свободно» второй раз не уменьшилось")
    void pay_doesNotReducePocketTwice() throws Exception {
        // Без зарплаты: «Свободно» на полгода только убывает, и каждый взнос до срока — вычет из него.
        BigDecimal p0 = pocketSixMonths();
        String id = goal("64000", today.plusMonths(3), true);
        assertThat(pocketSixMonths()).as("Т3").isEqualByComparingTo(p0.subtract(new BigDecimal("64000")));
        Map<String, Object> first = contributions(id).get(0);

        pay((String) first.get("id"), (BigDecimal) first.get("amount"));

        JsonNode goal = null;
        for (JsonNode f : json(mvc.perform(get("/api/v1/funds"))).get("funds")) if (f.get("id").asText().equals(id)) goal = f;
        assertThat(goal.get("currentBalance").decimalValue()).isEqualByComparingTo((BigDecimal) first.get("amount"));
        assertThat(pocketSixMonths()).as("Т4").isEqualByComparingTo(p0.subtract(new BigDecimal("64000")));
    }

    @Test
    @DisplayName("п. 8, Т7: внесённый взнос остаётся; сумма и срок пересчитывают взносы вперёд; выключили — будущие сняты")
    void edit_recomputesAhead_keepsPaid() throws Exception {
        salaryOn25th();
        String id = goal("64000", target, true);
        Map<String, Object> first = contributions(id).get(0);
        pay((String) first.get("id"), (BigDecimal) first.get("amount"));
        BigDecimal paid = (BigDecimal) first.get("amount");

        JsonNode preview = json(mvc.perform(get("/api/v1/funds/contributions/preview").param("amount", "80000")
                .param("targetDate", target.toString()).param("fundId", id)).andExpect(status().isOk()));
        edit(id, "80000", target, null);
        List<Map<String, Object>> afterAmount = contributions(id);
        assertThat(preview.get("count").asInt()).as("строка листа правки — взносы вперёд, без внесённого")
                .isEqualTo(afterAmount.size() - 1);
        assertThat(preview.get("monthly").decimalValue()).isEqualByComparingTo((BigDecimal) afterAmount.get(1).get("amount"));
        assertThat(afterAmount.get(0).get("id")).as("внесённый на месте").isEqualTo(first.get("id"));
        List<Map<String, Object>> ahead = afterAmount.subList(1, afterAmount.size());
        assertThat(dates(ahead)).isEqualTo(the25ths(target).subList(1, the25ths(target).size()));
        assertThat(sum(ahead)).isEqualByComparingTo(new BigDecimal("80000").subtract(paid));

        LocalDate later = target.plusMonths(2);
        edit(id, "80000", later, null);
        List<Map<String, Object>> afterDate = contributions(id);
        assertThat(afterDate.get(0).get("id")).isEqualTo(first.get("id"));
        assertThat(dates(afterDate.subList(1, afterDate.size()))).isEqualTo(the25ths(later).subList(1, the25ths(later).size()));
        assertThat(sum(afterDate.subList(1, afterDate.size()))).isEqualByComparingTo(new BigDecimal("80000").subtract(paid));

        edit(id, "80000", later, null);
        assertThat(contributions(id)).as("сумма и срок те же — взносы не переставлены")
                .extracting(r -> r.get("id")).isEqualTo(afterDate.stream().map(r -> r.get("id")).toList());

        edit(id, "80000", null, null);
        assertThat(contributions(id)).extracting(r -> r.get("id")).as("срок сняли — взносы к прежнему сняты")
                .containsExactly(first.get("id"));

        edit(id, "80000", later, true);
        assertThat(contributions(id)).hasSize(afterDate.size());

        edit(id, "80000", later, false);
        assertThat(contributions(id)).extracting(r -> r.get("id")).as("остался только внесённый")
                .containsExactly(first.get("id"));
    }

    @Test
    @DisplayName("п. 8: правка без «ставить взносы» у цели без взносов взносов не ставит; с ним — ставит")
    void edit_withoutFlag_doesNotSchedule() throws Exception {
        salaryOn25th();
        String id = goal("64000", target, null);

        edit(id, "70000", target, null);
        assertThat(contributions(id)).isEmpty();

        edit(id, "70000", target, true);
        assertThat(sum(contributions(id))).isEqualByComparingTo("70000");
    }

    @Test
    @DisplayName("п. 3 (ловушка ANO-207): у решённой цели со сроком и переводами «Свободно» уменьшается один раз; "
            + "без переводов — шагом 2а, как раньше")
    void fixedGoal_withTransfers_countedOnce() throws Exception {
        // Без зарплаты: «Свободно» на полгода только убывает, и всё, что держится до срока, — вычет из него.
        LocalDate soon = today.plusMonths(3);
        BigDecimal p0 = pocketSixMonths();
        String id = goal("64000", soon, null);
        jdbc.update("UPDATE target_funds SET wishlist_status = 'FIXED' WHERE id = ?::uuid", id);

        BigDecimal byStep2a = pocketSixMonths();
        assertThat(byStep2a).as("решённая без переводов — шаг 2а").isEqualByComparingTo(p0.subtract(new BigDecimal("64000")));

        mvc.perform(post("/api/v1/funds/" + id + "/contributions")).andExpect(status().isOk());

        assertThat(sum(contributions(id))).isEqualByComparingTo("64000");
        assertThat(pocketSixMonths()).as("переводы вместо шага 2а, не вдобавок")
                .isEqualByComparingTo(p0.subtract(new BigDecimal("64000")));

        // Внесли первый заранее и выключили взносы: остаток снова держит шаг 2а. Внесённый, снятые и прошедшая
        // плановая строка его не выключают — держит только незаплаченный перевод впереди.
        Map<String, Object> first = contributions(id).get(0);
        pay((String) first.get("id"), (BigDecimal) first.get("amount"));
        edit(id, "64000", soon, false);
        mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"date":"%s","type":"FUND_TRANSFER","plannedAmount":1000,"priority":"MEDIUM",
                                 "targetFundId":"%s"}""".formatted(today.minusDays(1), id)))
                .andExpect(status().isOk());
        assertThat(pocketSixMonths()).as("шаг 2а снова держит остаток")
                .isEqualByComparingTo(p0.subtract(new BigDecimal("64000")));
    }

    @Test
    @DisplayName("решённая цель вернулась в обсуждение — взносов вперёд нет; правка суммы в «Что с капиталом» их пересчитывает")
    void wishlistPaths() throws Exception {
        salaryOn25th();
        String fixed = goal("64000", target, null);
        jdbc.update("UPDATE target_funds SET wishlist_status = 'FIXED' WHERE id = ?::uuid", fixed);
        mvc.perform(post("/api/v1/funds/" + fixed + "/contributions")).andExpect(status().isOk());

        mvc.perform(patch("/api/v1/funds/" + fixed + "/wishlist-params").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"targetAmount":70000}"""))
                .andExpect(status().is2xxSuccessful());
        assertThat(sum(contributions(fixed))).isEqualByComparingTo("70000");

        mvc.perform(patch("/api/v1/funds/" + fixed + "/wishlist-status").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"OPEN","deleteArtifactRequested":false}"""))
                .andExpect(status().is2xxSuccessful());
        assertThat(contributions(fixed)).isEmpty();
    }

    @Test
    @DisplayName("правка серии взносов в журнале — «эту и следующие» — переводы ведут в ту же цель")
    void journalSeriesEdit_keepsGoal() throws Exception {
        salaryOn25th();
        String id = goal("64000", target, true);
        Map<String, Object> first = contributions(id).get(0);
        String ruleStart = ((java.sql.Date) first.get("date")).toLocalDate().toString();

        mvc.perform(put("/api/v1/events/" + first.get("id")).param("scope", "FOLLOWING")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"date":"%s","type":"FUND_TRANSFER","plannedAmount":9000,"description":"Отпуск",
                                 "targetFundId":"%s",
                                 "recurring":{"frequency":"MONTHLY","dayOfMonth":25,"startDate":"%s","endDate":"%s"}}"""
                                .formatted(ruleStart, id, ruleStart, the25ths(target).get(the25ths(target).size() - 1))))
                .andExpect(status().isOk());

        List<Map<String, Object>> rows = contributions(id);
        assertThat(dates(rows)).isEqualTo(the25ths(target));
        assertThat(rows).extracting(r -> (BigDecimal) r.get("amount"))
                .allSatisfy(a -> assertThat(a).isEqualByComparingTo("9000"));
    }

    @Test
    @DisplayName("удалённая цель взносов вперёд не держит")
    void deleteGoal_dropsContributions() throws Exception {
        salaryOn25th();
        String id = goal("64000", target, true);
        assertThat(contributions(id)).isNotEmpty();

        mvc.perform(delete("/api/v1/funds/" + id)).andExpect(status().isNoContent());

        assertThat(contributions(id)).isEmpty();
    }

    private BigDecimal pocketSixMonths() throws Exception {
        return json(mvc.perform(get("/api/v1/pocket").param("scope", "MONTHS:6")).andExpect(status().isOk()))
                .get("pocket").decimalValue();
    }

    private JsonNode json(ResultActions r) throws Exception {
        return om.readTree(r.andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String mainCard() {
        return jdbc.queryForObject("SELECT id::text FROM accounts WHERE user_id = ? AND is_default AND NOT is_deleted",
                String.class, me);
    }
}
