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
import ru.selfin.backend.service.AccountBalanceService;
import ru.selfin.backend.service.CapitalService;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * ANO-86 и ANO-87: деньги в копилке ходят в обе стороны, удаление их не уничтожает.
 *
 * <p>Проверяется ЗАКОН СОХРАНЕНИЯ, а не отдельные методы: перевод между своими деньгами капитал
 * не меняет. С Р10-А (ANO-212) копилка без счёта — доля основной карты: перевод остаток карты не
 * двигает, а свободные уменьшает строка «Уже в копилках». Утверждение о системе ловит дефект
 * независимо от того, в скольких местах записано правило — а оно записано не в одном.
 *
 * <p>План: {@code docs/superpowers/plans/2026-09-12-fund-money-flow.md}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class FundMoneyFlowIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired CapitalService capitalService;
    @Autowired AccountBalanceService accountBalanceService;

    /**
     * Возвращает денежное состояние к нулю перед каждым тестом.
     *
     * <p>Контейнер один на класс, и без этой уборки тесты протекают друг в друга: перевод на
     * 99 999 999 из проверки подтверждения уводил счёт в минус, и последующие тесты упирались
     * в проверку достаточности. Тесты становились зависимыми от порядка запуска — то есть
     * измеряли не то, что заявляют. Сиды (счета, категории) не трогаем, чистим только деньги.
     */
    @BeforeEach
    void resetMoneyState() {
        jdbc.update("DELETE FROM fund_transactions");
        // Все события, не только переводы: «потрачено» пишет трату (Р10-А).
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM fund_account_links");
        jdbc.update("DELETE FROM target_funds");
        jdbc.update("DELETE FROM balance_checkpoints");
    }

    /**
     * Даёт дефолтному счёту якорь, чтобы у продукта было основание для мнения о свободных
     * деньгах. Без якоря {@code freeMoneyAt} равен нулю, и ЛЮБОЙ перевод считался бы
     * превышением остатка — тест проверял бы не то, что заявляет.
     *
     * <p><b>Якорь ставится ВЧЕРАШНИМ днём, и это принципиально.</b> Перевод создаёт факт
     * сегодняшней датой, а по семантике дня якоря (ANO-15 §5) операции дня чекпоинта в
     * остаток не добавляются: при якоре «сегодня» счёт не уменьшился бы, копилка выросла, и
     * ликвид совпал бы с исходным ПО СОВПАДЕНИЮ — это дефект ANO-125, и он замаскировал бы
     * ровно то, что мы здесь проверяем. Тесты этого класса написаны так, чтобы измерять
     * поведение копилки, а не наткнуться на соседний дефект.
     */
    private void anchorDefaultAccount(String amount) {
        String accountId = jdbc.queryForObject(
                "SELECT id::text FROM accounts WHERE is_default = true AND is_deleted = false",
                String.class);
        jdbc.update("""
                INSERT INTO balance_checkpoints (id, date, amount, account_id, created_at)
                VALUES (gen_random_uuid(), CURRENT_DATE - 1, ?::numeric, ?::uuid, now())
                """, amount, accountId);
    }

    @Test
    @DisplayName("ANO-87: из копилки можно забрать деньги обратно")
    void withdraw_returnsMoneyToAccount() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        transfer(fundId, new BigDecimal("-5000"), null).andExpect(status().isOk());

        assertThat(fundBalance(fundId)).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("ANO-87: снять больше накопленного нельзя — в копилке столько нет")
    void withdraw_moreThanBalance_isRefused() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        transfer(fundId, new BigDecimal("-20001"), null).andExpect(status().isConflict());

        assertThat(fundBalance(fundId))
                .as("отказ не должен списать ничего").isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("ANO-87: перевод больше остатка требует подтверждения")
    void transfer_overBalance_needsConfirmation() throws Exception {
        // ANO-157: якорь здесь ОБЯЗАТЕЛЕН, и это не оснастка, а предмет. Без него тест
        // проходил, опираясь на дефект: свободных денег ноль, потому что продукт ничего не
        // знает, — и предупреждение приходило из незнания. Проверялось не правило ANO-87,
        // а тот самый ноль-незнание, который ANO-157 перестал считать запретом.
        anchorDefaultAccount("1000");
        String fundId = createFund("Отпуск");

        transfer(fundId, new BigDecimal("99999999"), null).andExpect(status().isConflict());
        assertThat(fundBalance(fundId))
                .as("без подтверждения не должно пройти ничего").isEqualByComparingTo("0");

        transfer(fundId, new BigDecimal("99999999"), true).andExpect(status().isOk());
        assertThat(fundBalance(fundId)).isEqualByComparingTo("99999999");
    }

    // ANO-156: здесь стоял deletedFund_dropsOutOfLiquid — он помечал копилку удалённой В
    // ОБХОД сервиса и проверял, что её деньги уйдут из ликвида. Проверялся фильтр
    // t.fund.deleted в запросе суммы копилок, и другого смысла у обхода не было.
    //
    // Фильтр снят намеренно: он применял флаг «удалена сейчас» ко всем прошлым датам и
    // переписывал историю. Гарантия ANO-86 переехала на компенсирующее движение, а обход
    // сервиса — это ровно обход компенсации, то есть больше не эквивалент удаления.
    //
    // Само утверждение не потеряно: delete_spent_dropsCapital проверяет то же самое —
    // капитал падает ровно на сумму — но через настоящий путь. Строки, удалённые в базе
    // руками до этой правки, лечит миграция V24 (DisposedFundMigrationIT).

    @Test
    @DisplayName("ANO-86: удаление копилки с деньгами без ответа — 409 с суммой")
    void delete_withMoney_withoutChoice_isRefused() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/funds/{id}", fundId))
                .andExpect(status().isConflict());

        assertThat(isDeleted(fundId)).as("отказ не должен удалять").isFalse();
    }

    @Test
    @DisplayName("ANO-86: «вернуть» — деньги возвращаются, капитал не меняется")
    void delete_return_givesMoneyBack() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        BigDecimal liquidStart = capitalService.cashLiquidAt(LocalDate.now());
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/funds/{id}?money=RETURN", fundId))
                .andExpect(status().isNoContent());

        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("возврат своих же денег не меняет чистую стоимость")
                .isEqualByComparingTo(liquidStart);
        assertThat(isDeleted(fundId)).isTrue();
    }

    @Test
    @DisplayName("ANO-86: «потрачено» — капитал падает ровно на сумму")
    void delete_spent_dropsCapital() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());
        BigDecimal liquidBefore = capitalService.cashLiquidAt(LocalDate.now());

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        assertThat(liquidBefore.subtract(capitalService.cashLiquidAt(LocalDate.now())))
                .as("вещь куплена — этих денег в чистой стоимости больше нет")
                .isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("ANO-156: компенсация считается по ДВИЖЕНИЯМ, а не по полю баланса")
    void delete_spent_compensatesRecordedMovements_notStoredField() throws Exception {
        // Поле current_balance и сумма движений МОГУТ разойтись, и компенсация по полю
        // оставила бы в сумме движений остаток — а он теперь, без фильтра по deleted, виден
        // в cashLiquidAt навсегда (найдено ревью PR #42).
        //
        // ANO-158 (16.09.2026): расхождение больше НЕ создаётся отвязкой от счёта — отвязка
        // возвращает копилке её собственные движения. Прежняя подготовка теста (привязать,
        // отвязать) теперь даёт сошедшиеся числа и предмет проверки не воспроизводит.
        // Поэтому расхождение вносится прямо в поле: ровно так выглядят строки, созданные
        // старой отвязкой до починки, и именно их продукт обязан пережить.
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        jdbc.update("UPDATE target_funds SET current_balance = 480000 WHERE id = ?::uuid", fundId);

        assertThat(fundBalance(fundId))
                .as("предпосылка теста: поле и движения действительно разошлись")
                .isNotEqualByComparingTo(movementSum(fundId));

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        assertThat(movementSum(fundId))
                .as("после выбытия сумма движений обязана быть нулём — иначе остаток "
                        + "навсегда сидит в капитале за каждую дату")
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject(
                "SELECT fact_amount FROM financial_events WHERE type = 'EXPENSE' AND is_deleted = false",
                BigDecimal.class))
                .as("тратится записанное движениями, а не раздутое поле (Р10-А)")
                .isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("ANO-158: отвязка от счёта возвращает копилке её движения, а не остаток счёта")
    void unlink_restoresOwnMovements_notAccountBalance() throws Exception {
        // Юниты на моках этого не покажут: там сумма движений — заглушка. Здесь она настоящая.
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());
        // Перевод — вчера: в день движения счёт копилки не меняется (срез 4, п. 6, решение владельца 22.11).
        jdbc.update("UPDATE fund_transactions SET transaction_date = CURRENT_DATE - 1 WHERE fund_id = ?::uuid", fundId);
        jdbc.update("UPDATE financial_events SET date = CURRENT_DATE - 1 WHERE target_fund_id = ?::uuid", fundId);

        String accountId = jdbc.queryForObject(
                "SELECT id::text FROM accounts WHERE is_default = true AND is_deleted = false",
                String.class);
        updateFund(fundId, accountId);   // на счёт: поле перестаёт быть источником правды
        updateFund(fundId, null);        // и обратно

        assertThat(fundBalance(fundId))
                .as("в копилку переводили 20 000 — столько она и держит; остаток счёта (480 000) "
                        + "остаётся деньгами счёта")
                .isEqualByComparingTo("20000");
        assertThat(movementSum(fundId))
                .as("поле и движения обязаны сойтись: одно число за одни деньги")
                .isEqualByComparingTo(fundBalance(fundId));
    }

    // ANO-163 + Р10-А: история привязок решает, сколько денег карты отложено в копилки на дату — это
    // число вычитают свободные и прошлые месяцы «Стратегии». Капитал от привязки не зависит вовсе:
    // деньги копилки без счёта лежат на карте, и привязка — ярлык, а не перемещение.

    @Test
    @DisplayName("ANO-163: привязка к счёту не переписывает прошлое отложенное; капитал не меняется (Р10-А)")
    void link_doesNotRewritePastEnvelopes() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        LocalDate past = LocalDate.now().minusMonths(1);
        contributeOn(fundId, new BigDecimal("20000"), past);
        BigDecimal pastBefore = accountBalanceService.envelopesAt(past);
        BigDecimal todayBefore = accountBalanceService.envelopesAt(LocalDate.now());
        BigDecimal liquidBefore = capitalService.cashLiquidAt(LocalDate.now());

        updateFund(fundId, firstTrackedAccountId());

        assertThat(accountBalanceService.envelopesAt(past))
                .as("месяц назад копилка была конвертом — сегодняшняя привязка этого не отменяет")
                .isEqualByComparingTo(pastBefore).isEqualByComparingTo("20000");
        assertThat(accountBalanceService.envelopesAt(LocalDate.now()))
                .as("сегодня копилка на счёте: её деньги — остаток счёта, отложенными на карте не считаются")
                .isEqualByComparingTo(todayBefore.subtract(new BigDecimal("20000")));
        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("привязка — ярлык: деньги не пропадают из капитала")
                .isEqualByComparingTo(liquidBefore);
    }

    @Test
    @DisplayName("ANO-163: отвязка не переписывает время, прожитое на счёте")
    void unlink_doesNotRewritePeriodOnAccount() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        LocalDate monthAgo = LocalDate.now().minusMonths(1);
        contributeOn(fundId, new BigDecimal("20000"), LocalDate.now().minusMonths(2));
        updateFund(fundId, firstTrackedAccountId());
        backdateOpenLink(fundId, monthAgo);
        BigDecimal onAccountBefore = accountBalanceService.envelopesAt(monthAgo);
        BigDecimal todayOnAccount = accountBalanceService.envelopesAt(LocalDate.now());

        updateFund(fundId, null);

        assertThat(accountBalanceService.envelopesAt(monthAgo))
                .as("месяц назад копилка жила на счёте — сегодняшняя отвязка этого не отменяет")
                .isEqualByComparingTo(onAccountBefore).isEqualByComparingTo("0");
        assertThat(accountBalanceService.envelopesAt(LocalDate.now()))
                .as("с отвязки её 20 000 снова отложены на карте (ANO-158)")
                .isEqualByComparingTo(todayOnAccount.add(new BigDecimal("20000")));
    }

    @Test
    @DisplayName("ANO-163: перепривязка со счёта на счёт закрывает один период и открывает другой")
    void relink_toAnotherAccount_closesAndOpens() throws Exception {
        String first = firstTrackedAccountId();
        String second = jdbc.queryForObject("""
                INSERT INTO accounts (name, kind, track_balance)
                VALUES ('Накопительный ANO-163', 'DEBIT', true) RETURNING id::text
                """, String.class);
        String fundId = createFund("Отпуск");

        updateFund(fundId, first);
        updateFund(fundId, second);

        String today = LocalDate.now().toString();
        assertThat(linkHistory(fundId))
                .as("первый период закрыт сегодня, второй открыт с сегодняшнего дня")
                .containsExactly(first + " " + today + ".." + today, second + " " + today + "..");
    }

    @Test
    @DisplayName("ANO-163: правка копилки без смены счёта историю не трогает")
    void updateSameAccount_leavesHistoryAlone() throws Exception {
        // Фронт шлёт accountId в каждой правке копилки. Без проверки «счёт сменился» каждое
        // переименование закрывало бы период и открывало новый — история превратилась бы в
        // журнал правок, а не привязок.
        String accountId = firstTrackedAccountId();
        String fundId = createFund("Отпуск");
        updateFund(fundId, accountId);

        updateFund(fundId, accountId);

        assertThat(linkHistory(fundId)).containsExactly(accountId + " " + LocalDate.now() + "..");
    }

    @Test
    @DisplayName("ANO-163: копилка, созданная на счёте, живёт на нём с сегодняшнего дня")
    void createOnAccount_recordsLinkFromToday() throws Exception {
        String accountId = firstTrackedAccountId();

        String body = mockMvc.perform(post("/api/v1/funds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Цель на карте\", \"targetAmount\": 1000000,"
                                + " \"accountId\": \"" + accountId + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fundId = objectMapper.readTree(body).get("id").asText();

        assertThat(linkHistory(fundId)).containsExactly(accountId + " " + LocalDate.now() + "..");
    }

    @Test
    @DisplayName("ANO-156: «потрачено» не переписывает прошлое")
    void delete_spent_doesNotRewriteHistory() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        LocalDate past = LocalDate.now().minusMonths(1);
        contributeOn(fundId, new BigDecimal("20000"), past);
        BigDecimal liquidPastBefore = capitalService.cashLiquidAt(past);

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        assertThat(capitalService.cashLiquidAt(past))
                .as("месяц назад деньги лежали в копилке — удаление сегодня не меняет прошлое")
                .isEqualByComparingTo(liquidPastBefore);
    }

    @Test
    @DisplayName("ANO-156: «вернуть» тоже не переписывает прошлое")
    void delete_return_doesNotRewriteHistory() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        LocalDate past = LocalDate.now().minusMonths(1);
        contributeOn(fundId, new BigDecimal("20000"), past);
        BigDecimal liquidPastBefore = capitalService.cashLiquidAt(past);

        mockMvc.perform(delete("/api/v1/funds/{id}?money=RETURN", fundId))
                .andExpect(status().isNoContent());

        assertThat(capitalService.cashLiquidAt(past))
                .as("возврат датируется сегодняшним днём и прошлого не касается")
                .isEqualByComparingTo(liquidPastBefore);
    }

    @Test
    @DisplayName("ANO-156: «потрачено» списывает деньги движением, а не флагом")
    void delete_spent_writesCompensatingMovement() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        assertThat(movementSum(fundId))
                .as("деньги ушли из копилки — это обязано быть записано движением")
                .isEqualByComparingTo("0");
        assertThat(fundBalance(fundId))
                .as("поле и сумма движений не имеют права разъезжаться")
                .isEqualByComparingTo("0");
        assertThat(fundTransferEvents(fundId))
                .as("события возврата быть не должно: деньги потрачены, а не возвращены")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("ANO-86: пустая копилка удаляется без выбора")
    void delete_emptyFund_needsNoChoice() throws Exception {
        String fundId = createFund("Пустая");

        mockMvc.perform(delete("/api/v1/funds/{id}", fundId))
                .andExpect(status().isNoContent());

        assertThat(isDeleted(fundId)).isTrue();
    }

    @Test
    @DisplayName("Р10-А: «потрачено» — трата сегодня на накопленное, с именем копилки, в «Цели»; переводы остаются переводами")
    void delete_spent_recordsSpendingToday_keepsTransfers() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());
        JsonNode before = pocket();

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        Map<String, Object> spending = jdbc.queryForMap("""
                SELECT e.event_kind, e.status, e.fact_amount, e.date, e.description, e.target_fund_id,
                       c.name AS category, c.is_system
                FROM financial_events e JOIN categories c ON c.id = e.category_id
                WHERE e.type = 'EXPENSE' AND e.is_deleted = false
                """);
        assertThat(spending.get("event_kind")).isEqualTo("FACT");
        assertThat(spending.get("status")).isEqualTo("EXECUTED");
        assertThat((BigDecimal) spending.get("fact_amount")).isEqualByComparingTo("20000");
        assertThat(spending.get("date").toString()).isEqualTo(LocalDate.now().toString());
        assertThat(spending.get("description")).isEqualTo("Отпуск");
        assertThat(spending.get("target_fund_id")).isNull();
        assertThat(spending.get("category")).isEqualTo("Цели");
        assertThat(spending.get("is_system")).isEqualTo(true);

        assertThat(jdbc.queryForObject(
                "SELECT description FROM financial_events WHERE target_fund_id = ?::uuid",
                String.class, fundId))
                .as("имя копилки приходит отдельным полем, технический текст в комментарий не записываем")
                .isNull();

        JsonNode after = pocket();
        assertThat(after.get("currentBalance").decimalValue())
                .as("деньги ушли с карты сейчас")
                .isEqualByComparingTo(before.get("currentBalance").decimalValue().subtract(new BigDecimal("20000")));
        assertThat(after.get("pocket").decimalValue())
                .as("свободные не меняются: эти деньги и так были отложены")
                .isEqualByComparingTo(before.get("pocket").decimalValue());
    }

    @Test
    @DisplayName("Р10-А, ревью Codex на #139: удалённая «Цели» — «потрачено» возвращает её, а не падает на уникальности имени")
    void delete_spent_revivesDeletedGoalsCategory() throws Exception {
        // Категория вида у владельца одна, считая удалённую (uq_categories_owner_system_kind); удаляет категории сам человек.
        jdbc.update("DELETE FROM categories WHERE name = 'Цели' OR system_kind = 'GOAL_SPENDING'");
        String deletedId = jdbc.queryForObject("""
                INSERT INTO categories (id, name, type, is_deleted, is_system, primary_income, forecast_enabled, system_kind)
                VALUES (gen_random_uuid(), 'Цели', 'INCOME', TRUE, FALSE, TRUE, TRUE, 'GOAL_SPENDING') RETURNING id::text
                """, String.class);
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/funds/{id}?money=SPENT", fundId))
                .andExpect(status().isNoContent());

        Map<String, Object> goals = jdbc.queryForMap("""
                SELECT id::text AS id, type, is_deleted, is_system, primary_income, forecast_enabled
                FROM categories WHERE name = 'Цели'
                """);
        assertThat(goals.get("id")).as("та же строка: вторую этого вида не завести").isEqualTo(deletedId);
        assertThat(goals.get("is_deleted")).isEqualTo(false);
        assertThat(goals.get("is_system")).isEqualTo(true);
        assertThat(goals.get("type")).isEqualTo("EXPENSE");
        assertThat(goals.get("primary_income")).isEqualTo(false);
        assertThat(goals.get("forecast_enabled"))
                .as("траты на цели — не обычные траты; у системной категории выключателя на экране нет")
                .isEqualTo(false);
        assertThat(jdbc.queryForObject(
                "SELECT category_id::text FROM financial_events WHERE type = 'EXPENSE' AND is_deleted = false",
                String.class)).isEqualTo(deletedId);
    }

    @Test
    @DisplayName("ANO-224: удалённая «Переводы в копилки» — перевод в копилку возвращает её, а не падает на уникальности имени")
    void transfer_revivesDeletedTransferCategory() throws Exception {
        String deletedId = deletedCategory("Переводы в копилки", "FUND_TRANSFER");
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");

        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        Map<String, Object> category = jdbc.queryForMap("""
                SELECT id::text AS id, type, is_deleted, is_system, primary_income, forecast_enabled
                FROM categories WHERE name = 'Переводы в копилки'
                """);
        assertThat(category.get("id")).as("та же строка: вторую этого вида не завести").isEqualTo(deletedId);
        assertThat(category.get("is_deleted")).isEqualTo(false);
        assertThat(category.get("is_system")).as("«Настройки» больше не дадут её удалить").isEqualTo(true);
        assertThat(category.get("type")).isEqualTo("EXPENSE");
        assertThat(category.get("primary_income")).isEqualTo(false);
        assertThat(category.get("forecast_enabled"))
                .as("у системной категории выключателя прогноза на экране нет").isEqualTo(false);
        assertThat(jdbc.queryForObject(
                "SELECT category_id::text FROM financial_events WHERE target_fund_id = ?::uuid",
                String.class, fundId)).isEqualTo(deletedId);
        assertThat(fundBalance(fundId)).isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("ANO-224: удалённая «Переводы в копилки» — план перевода без категории, как из быстрого ввода, тоже записывается")
    void transferPlan_revivesDeletedTransferCategory() throws Exception {
        String deletedId = deletedCategory("Переводы в копилки", "FUND_TRANSFER");
        String fundId = createFund("Отпуск");

        mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"date": "%s", "type": "FUND_TRANSFER", "plannedAmount": 5000,
                                 "priority": "MEDIUM", "targetFundId": "%s"}""".formatted(LocalDate.now(), fundId)))
                .andExpect(status().isOk());

        assertThat(jdbc.queryForObject(
                "SELECT category_id::text FROM financial_events WHERE target_fund_id = ?::uuid",
                String.class, fundId)).isEqualTo(deletedId);
        assertThat(jdbc.queryForObject(
                "SELECT is_deleted FROM categories WHERE id = ?::uuid", Boolean.class, deletedId)).isFalse();
    }

    @Test
    @DisplayName("ANO-268: имя удалённой системной «Накопление» и запасное взяли свои — перевод возвращает системную следующей по счёту, своя не тронута")
    void transfer_ownCategoriesTookSystemNames_revivesSystemUnderNextName() throws Exception {
        String systemId = deletedCategory("Накопление", "FUND_TRANSFER");
        try {
            String ownId = ownCategory("Накопление");
            ownCategory("Переводы в копилки");
            anchorDefaultAccount("500000");
            String fundId = createFund("Отпуск");

            transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

            String state = "SELECT name, is_deleted, is_system FROM categories WHERE id = ?::uuid";
            assertThat(jdbc.queryForMap(state, systemId)).as("две живые с одним именем база не пустит — перевод отвечал бы 409")
                    .containsEntry("name", "Накопление 2").containsEntry("is_deleted", false).containsEntry("is_system", true);
            assertThat(jdbc.queryForMap(state, ownId))
                    .containsEntry("name", "Накопление").containsEntry("is_deleted", false).containsEntry("is_system", false);
            assertThat(jdbc.queryForObject(
                    "SELECT category_id::text FROM financial_events WHERE target_fund_id = ?::uuid",
                    String.class, fundId)).isEqualTo(systemId);
        } finally {
            // resetMoneyState категорий не чистит: свои достались бы соседним тестам.
            resetMoneyState();
            jdbc.update("DELETE FROM categories WHERE name IN ('Накопление', 'Переводы в копилки') OR system_kind = 'FUND_TRANSFER'");
        }
    }

    @Test
    @DisplayName("Р10-А: сверка числом банка после перевода в копилку — дрейфа нет, капитал и свободно не растут")
    void reanchor_afterTransfer_noDrift_noDoubleCount() throws Exception {
        anchorDefaultAccount("54900");
        String fundId = createFund("кеке");
        transfer(fundId, new BigDecimal("10000"), true).andExpect(status().isOk());
        BigDecimal liquidBefore = capitalService.cashLiquidAt(LocalDate.now());

        JsonNode before = pocket();
        assertThat(before.get("currentBalance").decimalValue())
                .as("с карты ничего не уходило — «на счёте» прежнее").isEqualByComparingTo("54900");
        assertThat(before.get("pocket").decimalValue())
                .as("свободно — без отложенного в копилку").isEqualByComparingTo("44900");
        assertThat(before.get("breakdown").get(1).get("type").asText()).isEqualTo("ENVELOPE_FUNDS");
        assertThat(before.get("breakdown").get(1).get("amount").decimalValue()).isEqualByComparingTo("-10000");

        mockMvc.perform(post("/api/v1/balance-checkpoints")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + LocalDate.now() + "\", \"amount\": 54900}"))
                .andExpect(status().isCreated());

        JsonNode latest = objectMapper.readTree(mockMvc.perform(get("/api/v1/balance-checkpoints"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0);
        assertThat(latest.get("drift").decimalValue())
                .as("банк видит деньги копилки на карте — расхождения нет").isEqualByComparingTo("0");
        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("копилка не задваивается в капитале").isEqualByComparingTo(liquidBefore);
        assertThat(pocket().get("pocket").decimalValue())
                .as("и в свободных").isEqualByComparingTo("44900");

        JsonNode sandbox = objectMapper.readTree(mockMvc.perform(post("/api/v1/pocket/sandbox")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(sandbox.get("fitted").get("pocket").decimalValue())
                .as("примерка вычитает копилки так же, как карточка").isEqualByComparingTo("44900");
    }

    @Test
    @DisplayName("ANO-86: при «вернуть» журнал не переписывается — перевод и был переводом")
    void delete_return_keepsJournalWording() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        transfer(fundId, new BigDecimal("20000"), null).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/funds/{id}?money=RETURN", fundId))
                .andExpect(status().isNoContent());

        String description = jdbc.queryForObject(
                "SELECT description FROM financial_events"
                        + " WHERE target_fund_id = ?::uuid AND is_deleted = false"
                        + " ORDER BY created_at LIMIT 1",
                String.class, fundId);

        assertThat(description)
                .as("возврат денег не создаёт технический комментарий к переводу")
                .isNull();
    }

    // ── закон сохранения ─────────────────────────────────────────────────────

    @Test
    @DisplayName("закон сохранения: перевод туда и обратно не меняет ликвид")
    void conservation_transferRoundTrip_keepsLiquid() throws Exception {
        anchorDefaultAccount("500000");
        String fundId = createFund("Отпуск");
        BigDecimal start = capitalService.cashLiquidAt(LocalDate.now());

        transfer(fundId, new BigDecimal("15000"), null).andExpect(status().isOk());
        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("перемещение между своими деньгами не создаёт и не уничтожает их")
                .isEqualByComparingTo(start);

        transfer(fundId, new BigDecimal("-15000"), null).andExpect(status().isOk());
        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("и обратное перемещение тоже").isEqualByComparingTo(start);
    }

    @Test
    @DisplayName("копилка со счётом удаляется без выбора, остаток счёта не тронут")
    void accountBackedFund_deletesWithoutChoice() throws Exception {
        anchorDefaultAccount("500000");
        String accountId = firstTrackedAccountId();
        String fundId = createFundOnAccount("Цель на карте", accountId);
        BigDecimal liquidBefore = capitalService.cashLiquidAt(LocalDate.now());

        mockMvc.perform(delete("/api/v1/funds/{id}", fundId))
                .andExpect(status().isNoContent());

        assertThat(capitalService.cashLiquidAt(LocalDate.now()))
                .as("деньги лежат на счёте и никуда не делись — удалена только цель поверх них")
                .isEqualByComparingTo(liquidBefore);
        assertThat(isDeleted(fundId)).isTrue();
    }

    // ── оснастка ─────────────────────────────────────────────────────────────

    private JsonNode pocket() throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/v1/pocket"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** Копилка без счёта — базовый случай: у неё собственный баланс. */
    private String createFund(String name) {
        String id = jdbc.queryForObject("SELECT gen_random_uuid()::text", String.class);
        jdbc.update("""
                INSERT INTO target_funds
                    (id, name, target_amount, current_balance, status, purchase_type,
                     is_deleted, created_at)
                VALUES (?::uuid, ?, 1000000, 0, 'FUNDING', 'SAVINGS', false, now())
                """, id, name);
        return id;
    }

    /** Копилка поверх счёта — не базовый случай, своих денег не имеет (спека §4.6). */
    private String createFundOnAccount(String name, String accountId) {
        String id = jdbc.queryForObject("SELECT gen_random_uuid()::text", String.class);
        jdbc.update("""
                INSERT INTO target_funds
                    (id, name, target_amount, current_balance, status, purchase_type,
                     is_deleted, created_at, account_id)
                VALUES (?::uuid, ?, 1000000, 0, 'FUNDING', 'SAVINGS', false, now(), ?::uuid)
                """, id, name, accountId);
        return id;
    }

    /**
     * Дефолтный счёт, если он отслеживается. Порядок обязателен: тест перепривязки заводит
     * второй отслеживаемый счёт, и {@code LIMIT 1} без порядка отдавал бы то один, то другой.
     */
    private String firstTrackedAccountId() {
        return jdbc.queryForObject(
                "SELECT id::text FROM accounts WHERE is_deleted = false"
                        + " AND track_balance = true ORDER BY is_default DESC, created_at LIMIT 1",
                String.class);
    }

    /** @param confirm {@code null} — без подтверждения */
    private ResultActions transfer(String fundId, BigDecimal amount, Boolean confirm)
            throws Exception {
        String body = confirm == null
                ? "{\"amount\": " + amount.toPlainString() + "}"
                : "{\"amount\": " + amount.toPlainString() + ", \"confirm\": " + confirm + "}";
        return mockMvc.perform(post("/api/v1/funds/{id}/transfer", fundId)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private BigDecimal fundBalance(String fundId) {
        return jdbc.queryForObject(
                "SELECT current_balance FROM target_funds WHERE id = ?::uuid",
                BigDecimal.class, fundId);
    }

    /**
     * Взнос в копилку ПРОШЛОЙ датой: движение, событие FUND_TRANSFER и баланс копилки —
     * ровно то, что создал бы перевод, но задним числом.
     *
     * <p>Через API так нельзя: {@code doTransfer} всегда ставит сегодняшнюю дату. А без
     * прошлой даты дефект ANO-156 не воспроизводится вовсе — он весь про то, что удаление
     * сегодня меняет числа за прошлые месяцы.
     */
    private void contributeOn(String fundId, BigDecimal amount, LocalDate date) {
        String categoryId = jdbc.queryForObject(
                "SELECT id::text FROM categories WHERE type = 'EXPENSE' AND is_deleted = false LIMIT 1",
                String.class);
        jdbc.update("""
                INSERT INTO fund_transactions
                    (id, fund_id, idempotency_key, amount, transaction_date, is_deleted, created_at)
                VALUES (gen_random_uuid(), ?::uuid, gen_random_uuid(), ?::numeric, ?::date, false, now())
                """, fundId, amount.toPlainString(), date.toString());
        jdbc.update("""
                INSERT INTO financial_events
                    (id, date, category_id, type, fact_amount, status, priority,
                     is_deleted, event_kind, created_at, target_fund_id, description)
                VALUES (gen_random_uuid(), ?::date, ?::uuid, 'FUND_TRANSFER', ?::numeric,
                        'EXECUTED', 'MEDIUM', false, 'FACT', now(), ?::uuid, 'В копилку')
                """, date.toString(), categoryId, amount.toPlainString(), fundId);
        jdbc.update("UPDATE target_funds SET current_balance = ?::numeric WHERE id = ?::uuid",
                amount.toPlainString(), fundId);
    }

    /** Привязка копилки к счёту и отвязка обратно; {@code accountId == null} — отвязать. */
    private void updateFund(String fundId, String accountId) throws Exception {
        String body = accountId == null
                ? "{\"name\": \"Отпуск\", \"targetAmount\": 1000000}"
                : "{\"name\": \"Отпуск\", \"targetAmount\": 1000000, \"accountId\": \"" + accountId + "\"}";
        mockMvc.perform(put("/api/v1/funds/{id}", fundId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    /**
     * Сдвигает открытую привязку копилки на прошлую дату — как {@link #contributeOn} сдвигает
     * движения. Через API так нельзя: сервис ставит привязке сегодняшний день, и без прошлого
     * периода на счёте отвязке было бы нечего переписывать (ANO-163).
     */
    private void backdateOpenLink(String fundId, LocalDate from) {
        int updated = jdbc.update("""
                UPDATE fund_account_links SET linked_from = ?::date
                WHERE fund_id = ?::uuid AND linked_to IS NULL
                """, from.toString(), fundId);
        assertThat(updated)
                .as("привязка через API обязана оставить открытую строку истории")
                .isEqualTo(1);
    }

    /** История привязок строками «счёт с..по» по порядку; у открытого периода конца нет. */
    private List<String> linkHistory(String fundId) {
        return jdbc.queryForList("""
                SELECT account_id::text || ' ' || linked_from::text || '..'
                       || COALESCE(linked_to::text, '')
                FROM fund_account_links WHERE fund_id = ?::uuid
                ORDER BY linked_from, linked_to NULLS LAST
                """, String.class, fundId);
    }

    /** Сумма живых движений копилки — то самое, что складывает запрос суммы копилок. */
    private BigDecimal movementSum(String fundId) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM fund_transactions"
                        + " WHERE fund_id = ?::uuid AND is_deleted = false",
                BigDecimal.class, fundId);
    }

    /** Живых событий FUND_TRANSFER у копилки: «вернуть» добавляет второе, «потрачено» — нет. */
    private int fundTransferEvents(String fundId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM financial_events WHERE target_fund_id = ?::uuid"
                        + " AND is_deleted = false AND type = 'FUND_TRANSFER'",
                Integer.class, fundId);
        return n == null ? 0 : n;
    }

    /**
     * Удалённая категория — как после «Настроек», с признаками, которых у системной быть не должно.
     * Категория вида у владельца одна, считая удалённую (uq_categories_owner_system_kind), поэтому прежняя убирается.
     */
    private String deletedCategory(String name, String kind) {
        jdbc.update("DELETE FROM categories WHERE name = ? OR system_kind = ?", name, kind);
        return jdbc.queryForObject("""
                INSERT INTO categories (id, name, type, is_deleted, is_system, primary_income, forecast_enabled, system_kind)
                VALUES (gen_random_uuid(), ?, 'INCOME', TRUE, FALSE, TRUE, TRUE, ?) RETURNING id::text
                """, String.class, name, kind);
    }

    /** Своя категория — через API, как из «Настроек». */
    private String ownCategory(String name) throws Exception {
        return objectMapper.readTree(mockMvc.perform(post("/api/v1/categories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"" + name + "\", \"type\": \"EXPENSE\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private boolean isDeleted(String fundId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT is_deleted FROM target_funds WHERE id = ?::uuid", Boolean.class, fundId));
    }

}
