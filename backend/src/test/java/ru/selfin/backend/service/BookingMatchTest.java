package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.model.Category;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** П3 спринта 9, решение 83: на какую бронь похожа запись — подсказка формы «+» и карточки. */
class BookingMatchTest {

    static final Category HOUSING = Category.builder().id(UUID.randomUUID()).name("Жильё").build();
    static final Category OTHER = Category.builder().id(UUID.randomUUID()).name("Прочее").build();
    /** Пятница, 18 декабря 2026. */
    static final LocalDate REC = LocalDate.of(2026, 12, 18);

    static FinancialEvent booking(LocalDate date, String amount, String name) {
        return FinancialEvent.builder().id(UUID.randomUUID()).eventKind(EventKind.PLAN).date(date)
                .category(HOUSING).type(EventType.EXPENSE).priority(Priority.HIGH)
                .status(EventStatus.PLANNED).plannedAmount(new BigDecimal(amount)).description(name).build();
    }

    static FinancialEvent rent() {
        return booking(REC.plusDays(7), "40000", "Аренда");
    }

    static List<FinancialEvent> pick(Category category, String amount, String description, FinancialEvent... rows) {
        return pick(category, amount, description, Map.of(), rows);
    }

    static List<FinancialEvent> pick(Category category, String amount, String description, Map<UUID, BigDecimal> settled,
                                     FinancialEvent... rows) {
        return BookingMatch.pick(REC, category.getId(), EventType.EXPENSE, new BigDecimal(amount), description,
                List.of(rows), settled);
    }

    // ── два признака из трёх ─────────────────────────────────────────────

    @Test
    @DisplayName("категория и сумма, без названия — похожа")
    void categoryAndAmount() {
        FinancialEvent rent = rent();
        assertThat(pick(HOUSING, "40000", null, rent)).containsExactly(rent);
    }

    @Test
    @DisplayName("только категория — не похожа: лампочки в «Жильё» — не аренда")
    void categoryOnly_none() {
        assertThat(pick(HOUSING, "1500", null, rent())).isEmpty();
        assertThat(pick(HOUSING, "1500", "лампочки", rent())).isEmpty();
    }

    @Test
    @DisplayName("название и сумма в другой категории — похожа")
    void nameAndAmount_otherCategory() {
        FinancialEvent rent = rent();
        assertThat(pick(OTHER, "40000", "аренда", rent)).containsExactly(rent);
    }

    @Test
    @DisplayName("название и категория при другой сумме — похожа: оплата частью")
    void nameAndCategory_otherAmount() {
        FinancialEvent rent = rent();
        assertThat(pick(HOUSING, "20000", "Аренда", rent)).containsExactly(rent);
    }

    @Test
    @DisplayName("только сумма или только название — не похожа")
    void singleSignal_none() {
        assertThat(pick(OTHER, "40000", null, rent())).as("только сумма").isEmpty();
        assertThat(pick(OTHER, "20000", "аренда", rent())).as("только название").isEmpty();
    }

    // ── сумма ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("сумма — в пределах 10 % от остатка брони, границы включительно")
    void amountTolerance() {
        FinancialEvent rent = rent();
        assertThat(pick(HOUSING, "44000", null, rent)).containsExactly(rent);
        assertThat(pick(HOUSING, "44000.01", null, rent)).isEmpty();
        assertThat(pick(HOUSING, "36000", null, rent)).containsExactly(rent);
        assertThat(pick(HOUSING, "35999.99", null, rent)).isEmpty();
    }

    @Test
    @DisplayName("сумма сверяется с остатком: оплачено 20 000 из 40 000 — запись на 20 000 похожа")
    void amountAgainstRemainder() {
        FinancialEvent rent = rent();
        Map<UUID, BigDecimal> paid = Map.of(rent.getId(), new BigDecimal("20000"));
        assertThat(pick(HOUSING, "20000", null, paid, rent)).containsExactly(rent);
        assertThat(pick(HOUSING, "40000", null, paid, rent)).as("полная сумма — уже не остаток").isEmpty();
    }

    @Test
    @DisplayName("погашенная бронь — не кандидат")
    void settledBooking_none() {
        FinancialEvent rent = rent();
        assertThat(pick(HOUSING, "40000", "аренда", Map.of(rent.getId(), new BigDecimal("40000")), rent)).isEmpty();
    }

    // ── окно дат ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("окно — 10 дней до записи и 10 после, границы включительно")
    void dateWindow() {
        FinancialEvent late = booking(REC.minusDays(10), "40000", "Аренда");
        FinancialEvent early = booking(REC.plusDays(10), "40000", "Аренда");
        assertThat(pick(HOUSING, "40000", null, late)).containsExactly(late);
        assertThat(pick(HOUSING, "40000", null, early)).containsExactly(early);
        assertThat(pick(HOUSING, "40000", null, booking(REC.minusDays(11), "40000", "Аренда"))).isEmpty();
        assertThat(pick(HOUSING, "40000", null, booking(REC.plusDays(11), "40000", "Аренда"))).isEmpty();
    }

    // ── кто кандидат ─────────────────────────────────────────────────────

    @Test
    @DisplayName("ожидание, хотелка, доход, удалённая строка, запись и план с суммой в строке — не кандидаты")
    void onlyLiveExpenseBookings() {
        FinancialEvent expectation = rent();
        expectation.setPriority(Priority.MEDIUM);
        FinancialEvent wish = rent();
        wish.setPriority(Priority.LOW);
        FinancialEvent income = rent();
        income.setType(EventType.INCOME);
        FinancialEvent deleted = rent();
        deleted.setDeleted(true);
        FinancialEvent fact = rent();
        fact.setEventKind(EventKind.FACT);
        FinancialEvent legacy = rent();
        legacy.setFactAmount(new BigDecimal("40000"));
        FinancialEvent cancelled = rent();
        cancelled.setStatus(EventStatus.CANCELLED);   // ручка к ней не привяжет — подсказка её не называет (ревью Gemini)
        assertThat(pick(HOUSING, "40000", "аренда", expectation, wish, income, deleted, fact, legacy, cancelled)).isEmpty();
    }

    @Test
    @DisplayName("доход из «+» к брони не подсказывается")
    void incomeRecord_none() {
        assertThat(BookingMatch.pick(REC, HOUSING.getId(), EventType.INCOME, new BigDecimal("40000"), "аренда",
                List.of(rent()), Map.of())).isEmpty();
    }

    // ── название ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("название: одно содержит другое, без регистра, ё как е; короче трёх букв или пустое — не признак")
    void nameSignal() {
        FinancialEvent flat = booking(REC, "40000", "Аренда квартиры");
        assertThat(pick(OTHER, "40000", "аренда", flat)).containsExactly(flat);
        FinancialEvent yo = booking(REC, "5000", "Счёт за свет");
        assertThat(pick(OTHER, "5000", "счет за свет", yo)).containsExactly(yo);
        assertThat(pick(OTHER, "40000", "ар", flat)).as("две буквы").isEmpty();
        assertThat(pick(OTHER, "40000", "  ", flat)).as("пустое").isEmpty();
        FinancialEvent unnamed = booking(REC, "40000", null);
        assertThat(pick(OTHER, "40000", "аренда", unnamed)).as("у брони названия нет").isEmpty();
    }

    // ── порядок ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("три признака — впереди двух; при равных — ближе по дате")
    void order() {
        FinancialEvent rentNear = booking(REC.plusDays(2), "40000", "Аренда");
        FinancialEvent rentFar = booking(REC.minusDays(6), "40000", "Аренда");
        FinancialEvent internet = booking(REC.plusDays(1), "40000", "Интернет");
        assertThat(pick(HOUSING, "40000", "аренда", internet, rentFar, rentNear))
                .containsExactly(rentNear, rentFar, internet);
    }

    @Test
    @DisplayName("равные по признакам и дням — раньше по дате, потом по id: порядок не зависит от выдачи базы")
    void order_tieBreak() {
        FinancialEvent before = booking(REC.minusDays(3), "40000", "Аренда");
        FinancialEvent after = booking(REC.plusDays(3), "40000", "Аренда");
        before.setId(UUID.fromString("00000000-0000-0000-0000-000000000009"));   // по id вышла бы позже
        after.setId(UUID.fromString("00000000-0000-0000-0000-000000000008"));
        assertThat(pick(HOUSING, "40000", "аренда", after, before)).containsExactly(before, after);
        FinancialEvent first = booking(REC, "40000", "Аренда");
        first.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        FinancialEvent second = booking(REC, "40000", "Аренда");
        second.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));
        assertThat(pick(HOUSING, "40000", "аренда", second, first)).containsExactly(first, second);
    }
}
