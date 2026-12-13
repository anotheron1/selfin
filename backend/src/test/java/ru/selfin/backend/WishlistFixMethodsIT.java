package ru.selfin.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.service.CreditPaymentService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Срез 6, пп. 4–5 (ANO-109, ANO-110, ANO-38): «Решить» — одна запись. {@code POST /wishlist/items/{id}/fix} со способом
 * пишет параметры, статус и созданное одной транзакцией: разом — трата на дату, копить — цель с взносами планом,
 * частями — график платежей бронью, ставка от нуля. Дата — с завтра.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class WishlistFixMethodsIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @Autowired JdbcTemplate jdbc;
    /** Настоящий сервис графика; в проверке отказа он падает после записи параметров. */
    @MockitoSpyBean CreditPaymentService creditPayments;

    final LocalDate today = LocalDate.now();
    final LocalDate purchase = today.plusMonths(1).withDayOfMonth(10);

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM fund_transactions");
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        jdbc.update("DELETE FROM fund_account_links");
        jdbc.update("DELETE FROM target_funds");
    }

    private String wish() throws Exception {
        String body = mvc.perform(post("/api/v1/events/wishlist").contentType(MediaType.APPLICATION_JSON).content("""
                        {"description":"Велосипед","plannedAmount":30000,"date":"%s"}""".formatted(purchase)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return om.readTree(body).get("id").asText();
    }

    private ResultActions fix(String id, String body) throws Exception {
        return mvc.perform(post("/api/v1/wishlist/items/" + id + "/fix")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Map<String, Object> event(String id) {
        return jdbc.queryForMap("SELECT wishlist_status, date, planned_amount, converted_to_fund_id::text AS fund "
                + "FROM financial_events WHERE id = ?::uuid", id);
    }

    /** Живые плановые строки со ссылкой на копилку данного типа, по дате. */
    private List<Map<String, Object>> rows(String fundId, String type) {
        return jdbc.queryForList("""
                SELECT date, planned_amount AS amount, priority FROM financial_events
                WHERE target_fund_id = ?::uuid AND type = ? AND event_kind = 'PLAN' AND NOT is_deleted
                ORDER BY date""", fundId, type);
    }

    @Test
    @DisplayName("разом: хотелка решена тратой на дату, ничего не заводится")
    void once() throws Exception {
        String id = wish();

        fix(id, """
                {"sourceKind":"WISHLIST","amount":32000,"date":"%s","stretchMonths":3,"method":"ONCE"}""".formatted(purchase))
                .andExpect(status().isOk());

        Map<String, Object> e = event(id);
        assertThat(e.get("wishlist_status")).isEqualTo("FIXED");
        assertThat(((java.sql.Date) e.get("date")).toLocalDate()).isEqualTo(purchase);
        assertThat((BigDecimal) e.get("planned_amount")).isEqualByComparingTo("32000");
        assertThat(e.get("fund")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM target_funds", Integer.class)).isZero();
    }

    @Test
    @DisplayName("копить: хотелка — цель к дате с взносами планом на всю сумму")
    void save() throws Exception {
        String id = wish();
        LocalDate target = today.plusMonths(6).withDayOfMonth(1);

        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","stretchMonths":0,"method":"SAVE"}""".formatted(target))
                .andExpect(status().isOk());

        Map<String, Object> e = event(id);
        assertThat(e.get("wishlist_status")).isEqualTo("FIXED");
        String fund = (String) e.get("fund");
        Map<String, Object> goal = jdbc.queryForMap(
                "SELECT purchase_type, target_amount, target_date, wishlist_status FROM target_funds WHERE id = ?::uuid", fund);
        assertThat(goal.get("purchase_type")).isEqualTo("SAVINGS");
        assertThat(((java.sql.Date) goal.get("target_date")).toLocalDate()).isEqualTo(target);
        List<Map<String, Object>> transfers = rows(fund, "FUND_TRANSFER");
        assertThat(transfers).isNotEmpty();
        assertThat(transfers.stream().map(r -> (BigDecimal) r.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("30000");
    }

    @ParameterizedTest(name = "{0} % → {1} в месяц")
    @CsvSource({"18, 2750.40", "0, 2500.00"})
    @DisplayName("частями: 30 000 на 12 мес. — 12 платежей бронью с месяца после покупки")
    void parts(String rate, String pmt) throws Exception {
        String id = wish();

        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","stretchMonths":0,"method":"PARTS",
                 "creditRate":%s,"creditTermMonths":12}""".formatted(purchase, rate))
                .andExpect(status().isOk());

        Map<String, Object> e = event(id);
        assertThat(e.get("wishlist_status")).isEqualTo("FIXED");
        String fund = (String) e.get("fund");
        assertThat(jdbc.queryForObject("SELECT purchase_type FROM target_funds WHERE id = ?::uuid", String.class, fund))
                .isEqualTo("CREDIT");
        List<Map<String, Object>> payments = rows(fund, "EXPENSE");
        assertThat(payments).hasSize(12);
        assertThat(payments).allSatisfy(p -> {
            assertThat((BigDecimal) p.get("amount")).isEqualByComparingTo(pmt);
            assertThat(p.get("priority")).as("платёж — бронь").isEqualTo("HIGH");
        });
        assertThat(((java.sql.Date) payments.get(0).get("date")).toLocalDate()).isEqualTo(purchase.plusMonths(1));
    }

    @Test
    @DisplayName("частями: ставка ниже нуля — 400")
    void parts_negativeRate_400() throws Exception {
        String id = wish();

        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","method":"PARTS",
                 "creditRate":-1,"creditTermMonths":12}""".formatted(purchase))
                .andExpect(status().isBadRequest());

        assertThat(event(id).get("wishlist_status")).isEqualTo("OPEN");
    }

    @Test
    @DisplayName("п. 5: разом без даты или с сегодняшней — 400, хотелка в обсуждении")
    void once_dateFromTomorrow() throws Exception {
        String id = wish();

        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"method":"ONCE"}""").andExpect(status().isBadRequest());
        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","method":"ONCE"}""".formatted(today))
                .andExpect(status().isBadRequest());

        assertThat(event(id).get("wishlist_status")).isEqualTo("OPEN");
    }

    @Test
    @DisplayName("отказ на середине: график упал после записи параметров — ни статуса, ни копилки, ни правила")
    void failureMidway_writesNothing() throws Exception {
        String id = wish();
        doThrow(new IllegalStateException("сбой графика")).when(creditPayments).schedule(any());

        fix(id, """
                {"sourceKind":"WISHLIST","amount":31000,"date":"%s","method":"PARTS",
                 "creditRate":18,"creditTermMonths":12}""".formatted(purchase.plusDays(1)))
                .andExpect(status().is5xxServerError());

        Map<String, Object> e = event(id);
        assertThat(e.get("wishlist_status")).isEqualTo("OPEN");
        assertThat(e.get("fund")).isNull();
        assertThat((BigDecimal) e.get("planned_amount")).isEqualByComparingTo("30000");
        assertThat(((java.sql.Date) e.get("date")).toLocalDate()).isEqualTo(purchase);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM target_funds", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recurring_rule", Integer.class)).isZero();
    }

    private String fund(String json) throws Exception {
        String body = mvc.perform(post("/api/v1/funds").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return om.readTree(body).get("id").asText();
    }

    private static BigDecimal total(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> (BigDecimal) r.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    @DisplayName("ревью PR 2: кредит с графиком → «копить»: платежей нет, взносы на всю сумму")
    void creditFund_toSave_dropsPayments() throws Exception {
        String id = fund("""
                {"name":"Машина","targetAmount":30000,"targetDate":"%s","purchaseType":"CREDIT",
                 "creditRate":12,"creditTermMonths":12}""".formatted(purchase));
        fix(id, """
                {"sourceKind":"CREDIT","amount":30000,"date":"%s","stretchMonths":0}""".formatted(purchase))
                .andExpect(status().isOk());
        assertThat(rows(id, "EXPENSE")).as("предусловие: график стоит").hasSize(12);
        LocalDate target = today.plusMonths(6).withDayOfMonth(1);

        fix(id, """
                {"sourceKind":"CREDIT","amount":30000,"date":"%s","method":"SAVE"}""".formatted(target))
                .andExpect(status().isOk());

        assertThat(rows(id, "EXPENSE")).isEmpty();
        assertThat(total(rows(id, "FUND_TRANSFER"))).isEqualByComparingTo("30000");
        assertThat(jdbc.queryForObject("SELECT purchase_type FROM target_funds WHERE id = ?::uuid", String.class, id))
                .isEqualTo("SAVINGS");
    }

    @Test
    @DisplayName("ревью PR 2: цель со взносами → «частями» 0 %: переводов нет, 12 платежей по 2 500; правка на «Целях» — не 400")
    void goalWithContributions_toParts() throws Exception {
        String id = fund("""
                {"name":"Отпуск","targetAmount":30000,"targetDate":"%s","contributions":true}"""
                .formatted(today.plusMonths(6).withDayOfMonth(1)));
        assertThat(rows(id, "FUND_TRANSFER")).as("предусловие: взносы стоят").isNotEmpty();

        fix(id, """
                {"sourceKind":"SAVINGS","amount":30000,"date":"%s","method":"PARTS","creditRate":0,"creditTermMonths":12}"""
                .formatted(purchase))
                .andExpect(status().isOk());

        assertThat(rows(id, "FUND_TRANSFER")).isEmpty();
        assertThat(rows(id, "EXPENSE")).hasSize(12)
                .allSatisfy(p -> assertThat((BigDecimal) p.get("amount")).isEqualByComparingTo("2500"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/funds/" + id)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"name":"Отпуск у моря","targetAmount":30000,"targetDate":"%s","purchaseType":"CREDIT",
                                 "creditRate":0,"creditTermMonths":12}""".formatted(purchase)))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                                "/api/v1/funds/" + id + "/wishlist-params")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"targetAmount":30000,"creditRate":0}"""))
                .andExpect(status().is2xxSuccessful());
    }

    @Test
    @DisplayName("ревью PR 2: «Вернуть в обсуждение» с удалением после «частями» — копилки и платежей нет")
    void parts_thenBackToDiscussion_dropsAll() throws Exception {
        String id = wish();
        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","method":"PARTS","creditRate":18,"creditTermMonths":12}"""
                .formatted(purchase))
                .andExpect(status().isOk());
        String fund = (String) event(id).get("fund");

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                                "/api/v1/events/" + id + "/wishlist-status")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"status":"OPEN","deleteArtifact":true}"""))
                .andExpect(status().is2xxSuccessful());

        assertThat(rows(fund, "EXPENSE")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT is_deleted FROM target_funds WHERE id = ?::uuid", Boolean.class, fund)).isTrue();
        assertThat(event(id).get("wishlist_status")).isEqualTo("OPEN");
    }

    @ParameterizedTest
    @CsvSource({"100, 12", "18, 0", "18, 361"})
    @DisplayName("частями: ставка выше 99,99 или срок вне 1–360 — 400")
    void parts_bounds_400(String rate, String term) throws Exception {
        String id = wish();

        fix(id, """
                {"sourceKind":"WISHLIST","amount":30000,"date":"%s","method":"PARTS","creditRate":%s,"creditTermMonths":%s}"""
                .formatted(purchase, rate, term))
                .andExpect(status().isBadRequest());
    }
}
