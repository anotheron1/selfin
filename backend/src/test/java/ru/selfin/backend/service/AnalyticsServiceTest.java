package ru.selfin.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.dto.AnalyticsReportDto;
import ru.selfin.backend.dto.MultiMonthReportDto;
import ru.selfin.backend.dto.MultiMonthReportDto.*;
import ru.selfin.backend.model.Category;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.enums.CategoryType;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.repository.FinancialEventRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.*;

class AnalyticsServiceTest {

    private FinancialEventRepository eventRepository;
    private AnalyticsService service;

    private static final LocalDate TODAY = LocalDate.of(2026, 3, 15);

    @BeforeEach
    void setUp() {
        eventRepository = mock(FinancialEventRepository.class);
        service = new AnalyticsService(eventRepository);
    }

    // ─── buildPlanFact sort (via getReport) ───────────────────────────────────

    @Test
    @DisplayName("buildPlanFact: категории отсортированы по имени в русском алфавитном порядке")
    void planFact_categoriesSortedAlphabetically() {
        LocalDate monthStart = TODAY.withDayOfMonth(1);
        LocalDate monthEnd = TODAY.withDayOfMonth(TODAY.lengthOfMonth());

        List<FinancialEvent> events = List.of(
                expenseOn("Еда",    TODAY.withDayOfMonth(5), bd(10_000), bd(8_000)),
                expenseOn("Аренда", TODAY.withDayOfMonth(5), bd(30_000), bd(30_000)),
                expenseOn("Бензин", TODAY.withDayOfMonth(5), bd(5_000),  bd(3_300))
        );
        when(eventRepository.findAllByDeletedFalseAndDateBetween(monthStart, monthEnd))
                .thenReturn(events);

        AnalyticsReportDto report = service.getReport(TODAY);

        List<String> names = report.planFact().categories().stream()
                .map(c -> c.categoryName())
                .toList();
        assertThat(names).containsExactly("Аренда", "Бензин", "Еда");
    }

    // ─── getMultiMonthReport sort ─────────────────────────────────────────────

    @Test
    @DisplayName("getMultiMonthReport: строки категорий отсортированы по имени в русском алфавитном порядке")
    void multiMonth_categoriesSortedAlphabetically() {
        LocalDate start = TODAY.withDayOfMonth(1);
        LocalDate end   = TODAY.withDayOfMonth(TODAY.lengthOfMonth());
        LocalDate eventDate = TODAY.withDayOfMonth(5);

        List<FinancialEvent> events = List.of(
                expenseOn("Еда",    eventDate, bd(10_000), null),
                expenseOn("Аренда", eventDate, bd(30_000), null),
                expenseOn("Бензин", eventDate, bd(5_000),  null)
        );
        when(eventRepository.findAllByDeletedFalseAndDateBetween(start, end))
                .thenReturn(events);
        when(eventRepository.findFirstLiveRowDate()).thenReturn(eventDate);

        MultiMonthReportDto report = service.getMultiMonthReport(start, end);

        List<String> categoryLabels = report.rows().stream()
                .filter(r -> r.type() == RowType.CATEGORY)
                .map(RowDto::label)
                .toList();
        assertThat(categoryLabels).containsExactly("Аренда", "Бензин", "Еда");
    }

    // ─── «в кредит» вне «Ушло» (срез 5, п. 2; решение 67) ────────────────────

    @Test
    @DisplayName("отчёт месяца: покупка в кредит — не в категории, не в итоге, не в разбивке; она в списке месяца")
    void report_onCreditOutsideSpentAndInOwnList() {
        Category shop = category("Покупки", Priority.MEDIUM);
        FinancialEvent bought = fact(shop, TODAY.withDayOfMonth(3), bd(30_000), true, "Телевизор");
        FinancialEvent coffee = fact(shop, TODAY.withDayOfMonth(4), bd(500), false, "Кофе");
        monthReturns(bought, coffee);

        AnalyticsReportDto report = service.getReport(TODAY);

        assertThat(report.planFact().categories()).singleElement()
                .satisfies(c -> assertThat(c.fact()).isEqualByComparingTo("500"));
        assertThat(report.planFact().totalFactExpense()).isEqualByComparingTo("500");
        assertThat(report.priorityBreakdown().mediumFact()).isEqualByComparingTo("500");
        assertThat(report.creditPurchases()).containsExactly(new AnalyticsReportDto.CreditPurchase(
                "Телевизор", "Покупки", bd(30_000), TODAY.withDayOfMonth(3)));
    }

    @Test
    @DisplayName("отчёт месяца: возврат на кредитку — обычный расход; без отметки покупка — снова в категории")
    void report_repaymentIsExpense_unmarkedPurchaseBackInCategory() {
        Category shop = category("Покупки", Priority.MEDIUM);
        FinancialEvent repayment = fact(category("Кредитка", Priority.HIGH), TODAY.withDayOfMonth(10), bd(10_000), false,
                "Возврат на кредитку");
        FinancialEvent unmarked = fact(shop, TODAY.withDayOfMonth(3), bd(30_000), false, "Телевизор");
        monthReturns(repayment, unmarked);

        AnalyticsReportDto report = service.getReport(TODAY);

        assertThat(report.planFact().totalFactExpense()).isEqualByComparingTo("40000");
        assertThat(report.planFact().categories())
                .filteredOn(c -> c.categoryName().equals("Покупки")).singleElement()
                .satisfies(c -> assertThat(c.fact()).isEqualByComparingTo("30000"));
        assertThat(report.priorityBreakdown().highFact()).isEqualByComparingTo("10000");
        assertThat(report.creditPurchases()).isEmpty();
    }

    @Test
    @DisplayName("по месяцам: покупка в кредит — не в клетке и не в «Расходах»; клетка только с ней — прочерк; "
            + "«Куплено в кредит» после «Накопления»; «Доходы минус расходы» её не вычитает")
    void multiMonth_onCreditOwnRowOutsideExpenses() {
        LocalDate start = LocalDate.of(2026, 2, 1);
        LocalDate end = LocalDate.of(2026, 3, 31);
        Category shop = category("Покупки", Priority.MEDIUM);
        FinancialEvent febCoffee = fact(shop, LocalDate.of(2026, 2, 5), bd(500), false, "Кофе");
        FinancialEvent marchBought = fact(shop, LocalDate.of(2026, 3, 3), bd(30_000), true, "Телевизор");
        FinancialEvent salary = incomeOn("Зарплата", LocalDate.of(2026, 3, 5), bd(80_000), bd(80_000));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(start, end))
                .thenReturn(List.of(febCoffee, marchBought, salary));
        when(eventRepository.findFirstLiveRowDate()).thenReturn(start);

        MultiMonthReportDto report = service.getMultiMonthReport(start, end);

        assertThat(report.rows()).extracting(RowDto::type).containsExactly(RowType.TOTAL_INCOME, RowType.CATEGORY,
                RowType.TOTAL_EXPENSE, RowType.CATEGORY, RowType.TOTAL_FUND_TRANSFER, RowType.TOTAL_CREDIT,
                RowType.BALANCE);
        MonthValueDto marchShop = row(report, RowType.CATEGORY, "Покупки").values().get(1);
        assertThat(marchShop.actual()).as("в марте у «Покупок» только кредит — прочерк").isNull();
        assertThat(row(report, RowType.TOTAL_EXPENSE, "Расходы").values().get(1).actual()).isNull();
        RowDto credit = row(report, RowType.TOTAL_CREDIT, "Куплено в кредит");
        assertThat(credit.values().get(0).actual()).isNull();
        assertThat(credit.values().get(1).actual()).isEqualByComparingTo("30000");
        assertThat(credit.values().get(1).planned()).isEqualByComparingTo("0");
        assertThat(row(report, RowType.BALANCE, "Доходы минус расходы").values().get(1).actual())
                .isEqualByComparingTo("80000");
    }

    @Test
    @DisplayName("по месяцам: покупок в кредит в окне нет — строки «Куплено в кредит» нет")
    void multiMonth_noOnCredit_noCreditRow() {
        LocalDate start = TODAY.withDayOfMonth(1);
        LocalDate end = TODAY.withDayOfMonth(TODAY.lengthOfMonth());
        when(eventRepository.findAllByDeletedFalseAndDateBetween(start, end))
                .thenReturn(List.of(fact(category("Покупки", Priority.MEDIUM), TODAY, bd(500), false, "Кофе")));
        when(eventRepository.findFirstLiveRowDate()).thenReturn(TODAY);

        MultiMonthReportDto report = service.getMultiMonthReport(start, end);

        assertThat(report.rows()).extracting(RowDto::type).doesNotContain(RowType.TOTAL_CREDIT);
    }

    @Test
    @DisplayName("запись «в кредит» без суммы — не покупка: ни в списке, ни строкой «Куплено в кредит»")
    void onCreditWithoutAmount_notAPurchase() {
        // PATCH /events/{id}/fact с factAmount: null снимает сумму, отметка остаётся (ревью PR 1 без контекста).
        monthReturns(fact(category("Покупки", Priority.MEDIUM), TODAY, null, true, "Телевизор"));
        when(eventRepository.findFirstLiveRowDate()).thenReturn(TODAY);

        assertThat(service.getReport(TODAY).creditPurchases()).isEmpty();
        assertThat(service.getMultiMonthReport(TODAY.withDayOfMonth(1), TODAY.withDayOfMonth(TODAY.lengthOfMonth()))
                .rows()).extracting(RowDto::type).doesNotContain(RowType.TOTAL_CREDIT);
    }

    // ─── вид категории в строке (срез 5, п. 3) ───────────────────────────────

    @Test
    @DisplayName("строка отчёта: вид — из категории, а не из записи")
    void report_rowPriorityFromCategory() {
        FinancialEvent rent = fact(category("Аренда", Priority.HIGH), TODAY, bd(30_000), false, "Аренда");
        FinancialEvent food = fact(category("Еда", Priority.MEDIUM), TODAY, bd(8_000), false, "Еда");
        FinancialEvent cafe = fact(category("Кафе", Priority.LOW), TODAY, bd(2_000), false, "Кафе");
        rent.setPriority(Priority.LOW);
        cafe.setPriority(Priority.HIGH);
        monthReturns(rent, food, cafe);

        AnalyticsReportDto report = service.getReport(TODAY);

        assertThat(report.planFact().categories())
                .extracting(AnalyticsReportDto.CategoryPlanFact::categoryName, AnalyticsReportDto.CategoryPlanFact::priority)
                .containsExactly(tuple("Аренда", Priority.HIGH), tuple("Еда", Priority.MEDIUM), tuple("Кафе", Priority.LOW));
    }

    // ─── первый месяц (срез 5, п. 4; ANO-127) ────────────────────────────────

    @Test
    @DisplayName("отчёт месяца отдаёт дату первой строки; строк нет — null")
    void report_firstRowDate() {
        monthReturns();
        when(eventRepository.findFirstLiveRowDate()).thenReturn(LocalDate.of(2025, 10, 3));
        assertThat(service.getReport(TODAY).firstRowDate()).isEqualTo(LocalDate.of(2025, 10, 3));

        when(eventRepository.findFirstLiveRowDate()).thenReturn(null);
        assertThat(service.getReport(TODAY).firstRowDate()).isNull();
    }

    @Test
    @DisplayName("по месяцам: месяцы — с месяца первой строки; окно целиком раньше неё или строк нет — месяцев нет")
    void multiMonth_startsAtFirstMonth() {
        LocalDate start = LocalDate.of(2026, 1, 1);
        LocalDate end = LocalDate.of(2026, 3, 31);
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of());

        when(eventRepository.findFirstLiveRowDate()).thenReturn(LocalDate.of(2026, 2, 20));
        assertThat(service.getMultiMonthReport(start, end).months()).containsExactly("2026-02", "2026-03");

        when(eventRepository.findFirstLiveRowDate()).thenReturn(LocalDate.of(2025, 6, 1));
        assertThat(service.getMultiMonthReport(start, end).months()).containsExactly("2026-01", "2026-02", "2026-03");

        when(eventRepository.findFirstLiveRowDate()).thenReturn(LocalDate.of(2026, 4, 1));
        MultiMonthReportDto before = service.getMultiMonthReport(start, end);
        assertThat(before.months()).isEmpty();
        assertThat(before.rows()).isEmpty();

        when(eventRepository.findFirstLiveRowDate()).thenReturn(null);
        assertThat(service.getMultiMonthReport(start, end).months()).isEmpty();
    }

    // ─── buildPriorityBreakdown ───────────────────────────────────────────────

    @Test
    void buildPriorityBreakdown_aggregatesByPriorityAndKind() {
        FinancialEvent highPlan = makeEvent(EventKind.PLAN, Priority.HIGH, CategoryType.EXPENSE,
                BigDecimal.valueOf(10000), null);
        FinancialEvent highFact = makeEvent(EventKind.FACT, Priority.HIGH, CategoryType.EXPENSE,
                null, BigDecimal.valueOf(9000));
        FinancialEvent medPlan = makeEvent(EventKind.PLAN, Priority.MEDIUM, CategoryType.EXPENSE,
                BigDecimal.valueOf(5000), null);
        FinancialEvent incFact = makeEvent(EventKind.FACT, Priority.MEDIUM, CategoryType.INCOME,
                null, BigDecimal.valueOf(80000));

        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any()))
                .thenReturn(List.of(highPlan, highFact, medPlan, incFact));

        AnalyticsReportDto report = service.getReport(LocalDate.of(2026, 4, 9));

        AnalyticsReportDto.PriorityBreakdown b = report.priorityBreakdown();
        assertThat(b.highPlanned()).isEqualByComparingTo(BigDecimal.valueOf(10000));
        assertThat(b.highFact()).isEqualByComparingTo(BigDecimal.valueOf(9000));
        assertThat(b.mediumPlanned()).isEqualByComparingTo(BigDecimal.valueOf(5000));
        assertThat(b.mediumFact()).isEqualByComparingTo(BigDecimal.ZERO); // income fact must not pollute expense buckets
        assertThat(b.totalIncomeFact()).isEqualByComparingTo(BigDecimal.valueOf(80000));
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private void monthReturns(FinancialEvent... events) {
        when(eventRepository.findAllByDeletedFalseAndDateBetween(
                TODAY.withDayOfMonth(1), TODAY.withDayOfMonth(TODAY.lengthOfMonth()))).thenReturn(List.of(events));
    }

    private static RowDto row(MultiMonthReportDto report, RowType type, String label) {
        return report.rows().stream().filter(r -> r.type() == type && r.label().equals(label)).findFirst().orElseThrow();
    }

    private static Category category(String name, Priority priority) {
        return Category.builder().id(UUID.randomUUID()).name(name).type(CategoryType.EXPENSE).priority(priority).build();
    }

    /** Запись расхода без плана — как из «+»; {@code onCredit} — отметка «в кредит» (срез 4). */
    private static FinancialEvent fact(Category category, LocalDate date, BigDecimal amount, boolean onCredit,
            String description) {
        return FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(date)
                .category(category)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.FACT)
                .factAmount(amount)
                .status(EventStatus.EXECUTED)
                .priority(category.getPriority())
                .description(description)
                .onCredit(onCredit)
                .deleted(false)
                .build();
    }

    /** Факт-ребёнок, гасящий план на свою сумму (ANO-155). */
    private FinancialEvent factFor(FinancialEvent plan, LocalDate date, BigDecimal amount) {
        return FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(date)
                .category(plan.getCategory())
                .type(plan.getType())
                .eventKind(EventKind.FACT)
                .parentEventId(plan.getId())
                .factAmount(amount)
                .status(EventStatus.EXECUTED)
                .priority(Priority.MEDIUM)
                .deleted(false)
                .build();
    }

    private FinancialEvent makeEvent(EventKind kind, Priority priority, CategoryType catType,
            BigDecimal planned, BigDecimal fact) {
        EventType evtType = catType == CategoryType.INCOME ? EventType.INCOME : EventType.EXPENSE;
        Category cat = Category.builder()
                .id(UUID.randomUUID())
                .name("Test")
                .type(catType)
                .build();
        return FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(LocalDate.of(2026, 4, 5))
                .category(cat)
                .type(evtType)
                .eventKind(kind)
                .plannedAmount(planned)
                .factAmount(fact)
                .status(fact != null ? EventStatus.EXECUTED : EventStatus.PLANNED)
                .priority(priority)
                .deleted(false)
                .build();
    }

    private FinancialEvent expenseOn(String categoryName, LocalDate date,
            BigDecimal planned, BigDecimal fact) {
        Category cat = Category.builder()
                .id(UUID.randomUUID())
                .name(categoryName)
                .type(CategoryType.EXPENSE)
                .build();
        return FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(date)
                .category(cat)
                .type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN)
                .plannedAmount(planned)
                .factAmount(fact)
                .status(fact != null ? EventStatus.EXECUTED : EventStatus.PLANNED)
                .priority(Priority.MEDIUM)
                .deleted(false)
                .build();
    }

    private FinancialEvent incomeOn(String categoryName, LocalDate date,
            BigDecimal planned, BigDecimal fact) {
        Category cat = Category.builder()
                .id(UUID.randomUUID())
                .name(categoryName)
                .type(CategoryType.INCOME)
                .build();
        return FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(date)
                .category(cat)
                .type(EventType.INCOME)
                .eventKind(EventKind.PLAN)
                .plannedAmount(planned)
                .factAmount(fact)
                .status(fact != null ? EventStatus.EXECUTED : EventStatus.PLANNED)
                .priority(Priority.MEDIUM)
                .deleted(false)
                .build();
    }

    private static BigDecimal bd(long value) {
        return BigDecimal.valueOf(value);
    }
}
