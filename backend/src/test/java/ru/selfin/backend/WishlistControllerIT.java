package ru.selfin.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.model.Account;
import ru.selfin.backend.model.Category;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.AccountKind;
import ru.selfin.backend.model.enums.CategoryType;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.FundStatus;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.AccountRepository;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;
import ru.selfin.backend.repository.TargetFundRepository;
import ru.selfin.backend.repository.UserSettingsRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Интеграционные тесты HTTP-уровня для модуля /wishlist (Chunk 4).
 * Тестирует полный стек: HTTP → Controller → Service → Repository → БД (Testcontainers).
 *
 * <p>Ключевой field-mapping: {@code WishlistItemDto.targetDate} берётся из
 * {@code FinancialEvent.date}; чтобы хотелка дала непустую delta — у события должна быть
 * будущая {@code date} и {@code priority=LOW} (DB-constraint chk_wishlist_status_only_low).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class WishlistControllerIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper om;
    @Autowired FinancialEventRepository eventRepository;
    @Autowired TargetFundRepository fundRepository;
    @Autowired RecurringRuleRepository ruleRepository;
    @Autowired CategoryRepository categoryRepository;
    @Autowired UserSettingsRepository userSettingsRepository;
    @Autowired AccountRepository accountRepository;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @AfterEach
    void cleanDb() {
        // FK-safe order: события и фонды ссылаются друг на друга через converted_to_* (ON DELETE SET NULL),
        // recurring-правила ссылаются события. Чистим events → funds → rules → settings.
        // Факт ссылается на свой план (parent_event_id) — факты первыми (ANO-106).
        eventRepository.deleteAll(eventRepository.findAll().stream()
                .filter(e -> e.getEventKind() == EventKind.FACT).toList());
        eventRepository.deleteAll();
        fundRepository.deleteAll();
        ruleRepository.deleteAll();
        userSettingsRepository.deleteAll();
    }

    /** Первая не-удалённая EXPENSE-категория (засеяны миграцией V2). */
    private Category seededExpenseCategory() {
        return categoryRepository.findAll().stream()
                .filter(c -> !c.isDeleted() && c.getType() == CategoryType.EXPENSE)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No EXPENSE category found in DB"));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.1 — simulation happy path on empty DB
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void getSimulation_emptyDb_returnsDefaults() throws Exception {
        mockMvc.perform(get("/api/v1/wishlist/simulation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.thresholds").exists())
                .andExpect(jsonPath("$.thresholds.cashBufferMonths").doesNotExist());   // Р5: подушка одна — НЗ
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.2 — wishlist item appears in simulation with delta; DISMISSED — without delta (ANO-107)
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void getSimulation_wishlistEvent_appearsWithDelta_andDismissedComesWithoutDelta() throws Exception {
        Category cat = seededExpenseCategory();
        LocalDate targetDate = LocalDate.now().plusMonths(6);

        // OPEN wishlist event with a future date → produces a single-month negative delta.
        FinancialEvent openItem = eventRepository.save(FinancialEvent.builder()
                .priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.OPEN)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN)
                .status(EventStatus.PLANNED)
                .plannedAmount(new BigDecimal("150000"))
                .date(targetDate)
                .category(cat)
                .description("Новый ноутбук")
                .build());

        // DISMISSED wishlist event — приходит для раздела «Отложено», но в расчёт не входит (ANO-107).
        FinancialEvent dismissedItem = eventRepository.save(FinancialEvent.builder()
                .priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.DISMISSED)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN)
                .status(EventStatus.PLANNED)
                .plannedAmount(new BigDecimal("99000"))
                .date(LocalDate.now().plusMonths(3))
                .category(cat)
                .description("Отклонённая хотелка")
                .build());

        String body = mockMvc.perform(get("/api/v1/wishlist/simulation"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        var root = om.readValue(body, Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) root.get("items");

        // The OPEN item is present with kind=WISHLIST, matching targetDate and a 1-element negative delta.
        Map<String, Object> open = items.stream()
                .filter(i -> openItem.getId().toString().equals(i.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("OPEN wishlist item missing from simulation"));

        assertThat(open.get("kind")).isEqualTo("WISHLIST");
        assertThat(open.get("targetDate")).isEqualTo(targetDate.toString());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> delta = (List<Map<String, Object>>) open.get("delta");
        assertThat(delta).hasSize(1);
        assertThat(Double.parseDouble(delta.get(0).get("accountDelta").toString()))
                .as("wishlist outflow lowers the account")
                .isLessThan(0.0);

        // The DISMISSED item is present — the «Отложено» section reads it — with an empty delta.
        Map<String, Object> dismissed = items.stream()
                .filter(i -> dismissedItem.getId().toString().equals(i.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("DISMISSED item missing: «Отложено» has nothing to show"));
        assertThat(dismissed.get("status")).isEqualTo("DISMISSED");
        assertThat((List<?>) dismissed.get("delta"))
                .as("отложенная в расчёт не входит")
                .isEmpty();
    }

    @Test
    void dismissedItem_comesBackToDiscussion() throws Exception {
        // ANO-107: «Отложить» — не дорога в один конец. Отложенная видна без дельты, «Вернуть в
        // обсуждение» возвращает её в расчёт примерки. Было: отложенная пропадала из ответа.
        FinancialEvent src = eventRepository.save(
                datedWishlist("Велосипед", LocalDate.now().plusMonths(5)));

        setStatus(src, "DISMISSED");
        Map<String, Object> dismissed = simulationItem(src.getId());
        assertThat(dismissed.get("status")).isEqualTo("DISMISSED");
        assertThat((List<?>) dismissed.get("delta")).isEmpty();

        setStatus(src, "OPEN");
        Map<String, Object> back = simulationItem(src.getId());
        assertThat(back.get("status")).isEqualTo("OPEN");
        assertThat((List<?>) back.get("delta"))
                .as("вернувшаяся снова примеряется")
                .isNotEmpty();
    }

    private void setStatus(FinancialEvent src, String status) throws Exception {
        mockMvc.perform(patch("/api/v1/events/" + src.getId() + "/wishlist-status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isOk());
    }

    private Map<String, Object> simulationItem(UUID id) throws Exception {
        String body = mockMvc.perform(get("/api/v1/wishlist/simulation"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) om.readValue(body, Map.class).get("items");
        return items.stream()
                .filter(i -> id.toString().equals(i.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("item " + id + " missing from /wishlist/simulation"));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ANO-106 — сконвертированная хотелка не событие периода
    // ─────────────────────────────────────────────────────────────────────────
    // Ручку конверсии сняли (срез 6: «Решить» — одна запись /fix), а сконвертированные строки лежат в живых данных:
    // их состояние заводит ConvertedState — так, как его писала конверсия.

    @Test
    void convertedWishlist_isNotReturnedByPeriod_itsArtifactIs() throws Exception {
        // Замер 28.09 на стенде: после конверсии GET /events отдавал две одинаковые строки,
        // журнал их показывал и складывал в «Расходы … план» дважды. Факт в исходную строку
        // закрывал её, а созданный план оставался открытым — свободные считали покупку дважды.
        LocalDate day = LocalDate.now().plusMonths(3);
        FinancialEvent toPlan = eventRepository.save(datedWishlist("В план", day));
        FinancialEvent toFund = eventRepository.save(datedWishlist("В копилку", day));

        String planId = ConvertedState.toPlan(jdbc, toPlan.getId(), day);
        ConvertedState.toFund(jdbc, toFund.getId());

        List<String> ids = idsOnDay(day);
        assertThat(ids)
                .as("из двух одинаковых строк остаётся созданный план; хотелка, ставшая копилкой, — не план дня")
                .containsExactly(planId);
    }

    @Test
    void factRecordedIntoConvertedWishlist_staysVisible() throws Exception {
        // Деньги, записанные до правки в исходную строку, не пропадают: факт — не хотелка.
        LocalDate day = LocalDate.now();
        FinancialEvent src = eventRepository.save(datedWishlist("Факт в исходную", day.plusDays(1)));
        ConvertedState.toPlan(jdbc, src.getId(), day.plusDays(1));
        FinancialEvent fact = eventRepository.save(FinancialEvent.builder()
                .eventKind(EventKind.FACT).parentEventId(src.getId())
                .type(EventType.EXPENSE).status(EventStatus.EXECUTED)
                .priority(Priority.LOW).factAmount(new BigDecimal("1063"))
                .date(day).category(src.getCategory()).build());

        assertThat(idsOnDay(day)).contains(fact.getId().toString());
    }

    @Test
    void factPatchedIntoConvertedWishlistRow_keepsTheRow() throws Exception {
        // Ревью #109: старый путь PATCH /events/{id}/fact писал факт в саму строку. Строка с
        // деньгами остаётся в журнале — прячется только обязательство без факта. С Р3 (ANO-25)
        // путь закрыт, но такие строки могли остаться — заводим её данными.
        LocalDate day = LocalDate.now();
        FinancialEvent src = eventRepository.save(datedWishlist("Факт в строку", day.plusDays(1)));
        ConvertedState.toPlan(jdbc, src.getId(), day.plusDays(1));
        FinancialEvent legacy = eventRepository.findById(src.getId()).orElseThrow();
        legacy.setFactAmount(new BigDecimal("1063"));
        legacy.setStatus(EventStatus.EXECUTED);
        eventRepository.save(legacy);

        assertThat(idsOnDay(day.plusDays(1))).contains(src.getId().toString());
    }

    private List<String> idsOnDay(LocalDate day) throws Exception {
        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", day.toString())
                        .param("endDate", day.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> events = om.readValue(listJson, List.class);
        return events.stream().map(e -> (String) e.get("id")).toList();
    }

    private FinancialEvent datedWishlist(String description, LocalDate date) {
        return FinancialEvent.builder()
                .priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.OPEN)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN)
                .status(EventStatus.PLANNED)
                .plannedAmount(new BigDecimal("150000"))
                .date(date)
                .category(seededExpenseCategory())
                .description(description)
                .build();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.4 — сконвертированную хотелку не решить второй раз: 409
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void convertedWishlist_fixAgain_returns409_referencingExistingArtifact() throws Exception {
        LocalDate targetDate = LocalDate.now().plusMonths(4);
        FinancialEvent src = eventRepository.save(datedWishlist("Двойная конверсия", targetDate));
        UUID artifactId = UUID.fromString(ConvertedState.toPlan(jdbc, src.getId(), null));

        mockMvc.perform(post("/api/v1/wishlist/items/" + src.getId() + "/fix")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sourceKind":"WISHLIST","method":"ONCE","amount":120000,"date":"%s"}
                                """.formatted(targetDate)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // The conflict left the source untouched: it still references the original (existing) artifact id.
        FinancialEvent reloaded = eventRepository.findById(src.getId()).orElseThrow();
        assertThat(reloaded.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        assertThat(reloaded.getPlannedAmount()).as("отказ ничего не записал").isEqualByComparingTo("150000");
        assertThat(reloaded.getConvertedToEventId())
                .as("repeat fix must not replace or clear the existing artifact reference")
                .isEqualTo(artifactId);

        long artifactsAtDate = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted()
                        && e.getWishlistStatus() == null
                        && e.getEventKind() == EventKind.PLAN
                        && targetDate.equals(e.getDate()))
                .count();
        assertThat(artifactsAtDate)
                .as("exactly one artifact event should exist after a failed repeat")
                .isEqualTo(1);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.6 — status FIXED→OPEN preserves the converted artifact
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void statusFixedToOpen_preservesArtifact() throws Exception {
        FinancialEvent src = eventRepository.save(
                datedWishlist("Хотелка, которую открутят назад", LocalDate.now().plusMonths(5)));
        UUID artifactId = UUID.fromString(ConvertedState.toPlan(jdbc, src.getId(), null));

        // Move the source back to OPEN ("вернуть в обсуждение"). This now SUCCEEDS: the former
        // chk_event_converted_only_fixed constraint was dropped, because a converted item may
        // legitimately return to OPEN/DISMISSED while keeping its conversion link. The void
        // controller method maps to 200 OK on success, and the artifact reference is preserved.
        mockMvc.perform(patch("/api/v1/events/" + src.getId() + "/wishlist-status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"OPEN"}
                                """))
                .andExpect(status().isOk());

        // Source is OPEN again, convertedToEventId is still set, and the artifact event still
        // exists and is not deleted.
        FinancialEvent reloaded = eventRepository.findById(src.getId()).orElseThrow();
        assertThat(reloaded.getWishlistStatus())
                .as("FIXED→OPEN status change must take effect")
                .isEqualTo(WishlistStatus.OPEN);
        assertThat(reloaded.getConvertedToEventId())
                .as("converted artifact reference must survive a FIXED→OPEN status change")
                .isEqualTo(artifactId);

        assertThat(eventRepository.findById(artifactId))
                .as("the converted artifact event must still exist")
                .isPresent()
                .hasValueSatisfying(a -> assertThat(a.isDeleted()).isFalse());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.7 — settings round-trip + validation
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void wishlistSettings_roundTrip_oldCushionFieldIgnored_andRejectsNegativeCapital() throws Exception {
        // Р5 (ANO-93): старый клиент — страница из кэша, сеятель CI из main — шлёт и подушку.
        // Запись проходит, поле пропускается: подушка одна — НЗ.
        mockMvc.perform(put("/api/v1/settings/wishlist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"capitalThresholdRub":1000000,"cashBufferMonths":2.0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capitalThresholdRub").value(1000000))
                .andExpect(jsonPath("$.cashBufferMonths").doesNotExist());

        // GET returns the same values.
        mockMvc.perform(get("/api/v1/settings/wishlist"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capitalThresholdRub").value(1000000))
                .andExpect(jsonPath("$.cashBufferMonths").doesNotExist());

        // PUT with a negative capital threshold is rejected with 400.
        mockMvc.perform(put("/api/v1/settings/wishlist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"capitalThresholdRub":-1}
                                """))
                .andExpect(status().isBadRequest());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.8 — FIXED-without-conversion wishlist item affects /strategy timeline
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void fixedWishlistItem_affectsStrategyTimeline() throws Exception {
        Category cat = seededExpenseCategory();
        LocalDate targetDate = LocalDate.now().plusMonths(6);
        String targetYm = YearMonth.now().plusMonths(6).toString();   // "YYYY-MM"
        BigDecimal amount = new BigDecimal("300000");

        // FIXED wishlist event WITHOUT conversion → contributes a delta overlay onto /strategy.
        FinancialEvent fixed = eventRepository.save(FinancialEvent.builder()
                .priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.FIXED)
                .convertedToEventId(null)
                .convertedToFundId(null)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN)
                .status(EventStatus.PLANNED)
                .plannedAmount(amount)
                .date(targetDate)
                .category(cat)
                .description("Зафиксированная хотелка")
                .build());

        double withFixed = balanceAtMonth(targetYm);

        // Move it to DISMISSED → overlay disappears; the baseline PLAN contribution is unchanged
        // across both calls, so the difference isolates exactly the FIXED overlay.
        mockMvc.perform(patch("/api/v1/events/" + fixed.getId() + "/wishlist-status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"DISMISSED"}
                                """))
                .andExpect(status().isOk());

        double withoutFixed = balanceAtMonth(targetYm);

        assertThat(withFixed)
                .as("the FIXED outflow must lower the strategy balance vs. the dismissed state")
                .isLessThan(withoutFixed);
        assertThat(withoutFixed - withFixed)
                .as("removing the FIXED overlay restores exactly the item amount (within rounding)")
                .isCloseTo(amount.doubleValue(), org.assertj.core.data.Offset.offset(1.0));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ANO-162 — «Что с капиталом» пишет только параметры примерки
    // ─────────────────────────────────────────────────────────────────────────
    //
    // Раньше блок писал примерку полной перезаписью (PUT /funds, PUT /events) тем, что знал.
    // Замер 28.09: копилка на счёте «Эталон» отвязывалась — накоплено 5 000 → 0; хотелка без
    // описания получала имя категории и теряла исходный текст; у хотелки без срока подкрученная
    // сумма не писалась вовсе — PUT /events требует дату.

    /** Отслеживаемый счёт, на котором может жить цель: не кредитка (§3.3). */
    private UUID trackedSavingsAccountId() {
        return accountRepository.findAll().stream()
                .filter(a -> !a.isDeleted() && a.isTrackBalance() && a.getKind() != AccountKind.CREDIT)
                .map(Account::getId)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No tracked non-credit account in DB"));
    }

    @Test
    void wishlistParams_fundOnAccount_keepsAccount_andWritesOnlyParams() throws Exception {
        UUID accountId = trackedSavingsAccountId();
        String body = mockMvc.perform(post("/api/v1/funds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "name", "Первый взнос", "targetAmount", 1000000,
                                "purchaseType", "CREDIT", "creditRate", 12, "creditTermMonths", 24,
                                "accountId", accountId.toString()))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID fundId = UUID.fromString(om.readTree(body).get("id").asText());
        mockMvc.perform(patch("/api/v1/funds/{id}/wishlist-status", fundId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"OPEN\"}"))
                .andExpect(status().isOk());

        LocalDate date = LocalDate.now().plusMonths(8);
        mockMvc.perform(patch("/api/v1/funds/{id}/wishlist-params", fundId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "targetAmount", 900000, "targetDate", date.toString(),
                                "creditRate", 11.5, "creditTermMonths", 36))))
                .andExpect(status().isOk());

        TargetFund after = fundRepository.findById(fundId).orElseThrow();
        assertThat(after.getAccountId()).as("копилка остаётся на счёте").isEqualTo(accountId);
        assertThat(after.getName()).isEqualTo("Первый взнос");
        assertThat(after.getPurchaseType()).isEqualTo(FundPurchaseType.CREDIT);
        assertThat(after.getTargetAmount()).isEqualByComparingTo("900000");
        assertThat(after.getTargetDate()).isEqualTo(date);
        assertThat(after.getCreditRate()).isEqualByComparingTo("11.5");
        assertThat(after.getCreditTermMonths()).isEqualTo(36);
        assertThat(after.getWishlistStatus()).as("статус пишет не эта запись").isEqualTo(WishlistStatus.OPEN);
    }

    @Test
    void wishlistParams_eventWithDescriptionAndRawInput_keepsThem() throws Exception {
        Category cat = seededExpenseCategory();
        String body = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "date", LocalDate.now().plusDays(10).toString(),
                                "categoryId", cat.getId().toString(), "type", "EXPENSE",
                                "plannedAmount", 1212, "priority", "LOW",
                                "description", "Велокресло", "rawInput", "Велокресло детское"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(om.readTree(body).get("id").asText());
        mockMvc.perform(patch("/api/v1/events/{id}/wishlist-status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"OPEN\"}"))
                .andExpect(status().isOk());

        LocalDate date = LocalDate.now().plusDays(20);
        mockMvc.perform(patch("/api/v1/events/{id}/wishlist-params", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "plannedAmount", 57000, "date", date.toString()))))
                .andExpect(status().isOk());

        FinancialEvent after = eventRepository.findById(id).orElseThrow();
        assertThat(after.getPlannedAmount()).isEqualByComparingTo("57000");
        assertThat(after.getDate()).isEqualTo(date);
        assertThat(after.getDescription()).isEqualTo("Велокресло");
        assertThat(after.getRawInput()).as("исходный текст — то, что человек напечатал")
                .isEqualTo("Велокресло детское");
        assertThat(after.getCategory().getId()).isEqualTo(cat.getId());
        assertThat(after.getPriority()).isEqualTo(Priority.LOW);
    }

    @Test
    void wishlistParams_datelessWishlist_writesAmount_keepsNoDate() throws Exception {
        String body = mockMvc.perform(post("/api/v1/events/wishlist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "description", "Проба без срока", "plannedAmount", 1111))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(om.readTree(body).get("id").asText());

        mockMvc.perform(patch("/api/v1/events/{id}/wishlist-params", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"plannedAmount\": 618800}"))
                .andExpect(status().isOk());

        FinancialEvent after = eventRepository.findById(id).orElseThrow();
        assertThat(after.getPlannedAmount()).isEqualByComparingTo("618800");
        assertThat(after.getDate()).as("срок не выдумывается (ANO-29)").isNull();
    }

    @Test
    void wishlistParams_notAWishlistItem_returns404() throws Exception {
        // Граница: запись параметров — только у хотелки. На старом коде ручки нет — тоже 404,
        // поэтому красным на старом коде этот тест быть не может.
        Category cat = seededExpenseCategory();
        String body = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(Map.of(
                                "date", LocalDate.now().plusDays(5).toString(),
                                "categoryId", cat.getId().toString(), "type", "EXPENSE",
                                "plannedAmount", 700, "priority", "LOW"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID eventId = UUID.fromString(om.readTree(body).get("id").asText());
        mockMvc.perform(patch("/api/v1/events/{id}/wishlist-params", eventId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"plannedAmount\": 800}"))
                .andExpect(status().isNotFound());

        String fund = mockMvc.perform(post("/api/v1/funds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Не хотелка\", \"targetAmount\": 1000}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID fundId = UUID.fromString(om.readTree(fund).get("id").asText());
        mockMvc.perform(patch("/api/v1/funds/{id}/wishlist-params", fundId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetAmount\": 2000}"))
                .andExpect(status().isNotFound());
    }

    /** GET /api/v1/strategy/timeline and read {@code balance} of the point with the given yearMonth. */
    private double balanceAtMonth(String yearMonth) throws Exception {
        String body = mockMvc.perform(get("/api/v1/strategy/timeline"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var dto = om.readValue(body, Map.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> points = (List<Map<String, Object>>) dto.get("points");
        Map<String, Object> point = points.stream()
                .filter(p -> yearMonth.equals(p.get("yearMonth")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no timeline point for " + yearMonth));
        return Double.parseDouble(point.get("balance").toString());
    }
}
