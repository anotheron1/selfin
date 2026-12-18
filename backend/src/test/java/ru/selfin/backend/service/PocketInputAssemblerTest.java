package ru.selfin.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.dto.MonthlyForecastDto;
import ru.selfin.backend.dto.pocket.EventSnapshot;
import ru.selfin.backend.dto.pocket.PocketScope;
import ru.selfin.backend.dto.pocket.SandboxRef;
import ru.selfin.backend.dto.pocket.SyntheticKind;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.repository.TargetFundRepository;
import ru.selfin.backend.testsupport.AccountFixtures;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Резервирование FIXED-копилок в baseline (ANO-16 §6): раскладка, края, baselineRefs. */
class PocketInputAssemblerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 3, 1);
    private static final PocketScope MONTHS_6 = new PocketScope(PocketScope.Type.MONTHS, 6, null);

    private FinancialEventRepository eventRepository;
    private TargetFundRepository fundRepository;
    private CategoryRepository categoryRepository;
    private AccountBalanceService accountBalanceService;
    private PredictionService predictionService;
    private RecurringRuleService recurringRuleService;
    private PocketInputAssembler assembler;

    @BeforeEach
    void setUp() {
        eventRepository = mock(FinancialEventRepository.class);
        fundRepository = mock(TargetFundRepository.class);
        categoryRepository = mock(CategoryRepository.class);
        accountBalanceService = mock(AccountBalanceService.class);
        when(accountBalanceService.fundLinks()).thenReturn(new FundLinks(List.of(), null));
        predictionService = mock(PredictionService.class);
        recurringRuleService = mock(RecurringRuleService.class);

        // По умолчанию — «дефолтного счёта нет» (Mockito отдаёт Optional.empty() на
        // незастабленный Optional-метод): тот же эффект, что раньше давал пустой
        // checkpointRepository.findTopByOrderByDateDesc() — чекпоинта нет вовсе.
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of());
        when(eventRepository.findOverdueMandatoryExpenses(any(), any())).thenReturn(List.of());
        when(eventRepository.findByWishlistStatusInAndDeletedFalse(any())).thenReturn(List.of());
        when(eventRepository.findPlannedIncomeDates(any(), any(), anyBoolean(), any())).thenReturn(List.of());
        when(predictionService.forecastFromEvents(any(), any(), any()))
                .thenReturn(new MonthlyForecastDto(List.of(), BigDecimal.ZERO));
        when(fundRepository.findByWishlistStatusAndDeletedFalse(WishlistStatus.FIXED))
                .thenReturn(List.of());
        // По умолчанию — «счетов, кроме дефолтного, нет»: эти тесты про резервирование
        // копилок и горизонт, а не про счета (ANO-9 Task 2.2 покрыта отдельно).
        when(accountBalanceService.snapshot(any(), any()))
                .thenReturn(new AccountBalanceService.Snapshot(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
        // Все копилки этого класса — виртуальные конверты (accountId == null), у них накопленное
        // и есть собственное поле. Правило «копилка на счёте берёт остаток счёта» (§3.3) живёт
        // в AccountBalanceService.fundBalanceAt и покрыто TargetFundAccountTest; здесь мок
        // повторяет только ветку конверта, чтобы не подменять проверяемое поведение.
        when(accountBalanceService.fundBalanceAt(any(), any()))
                .thenAnswer(inv -> ((TargetFund) inv.getArgument(0)).getCurrentBalance());

        assembler = new PocketInputAssembler(eventRepository,
                predictionService, recurringRuleService, fundRepository, categoryRepository,
                accountBalanceService);
    }

    private static TargetFund fund(String name, long target, long balance,
                                   LocalDate targetDate, FundPurchaseType type) {
        return TargetFund.builder()
                .id(UUID.randomUUID())
                .name(name)
                .targetAmount(BigDecimal.valueOf(target))
                .currentBalance(BigDecimal.valueOf(balance))
                .targetDate(targetDate)
                .purchaseType(type)
                .wishlistStatus(WishlistStatus.FIXED)
                .build();
    }

    /** Плановый перевод в цель — строка её взносов. */
    private static ru.selfin.backend.model.FinancialEvent transfer(TargetFund to, LocalDate date, EventStatus status) {
        return ru.selfin.backend.model.FinancialEvent.builder()
                .id(UUID.randomUUID()).date(date).type(ru.selfin.backend.model.enums.EventType.FUND_TRANSFER)
                .eventKind(ru.selfin.backend.model.EventKind.PLAN).status(status)
                .priority(ru.selfin.backend.model.enums.Priority.MEDIUM).plannedAmount(BigDecimal.valueOf(1_000))
                .targetFundId(to.getId()).build();
    }

    private void fixedFunds(TargetFund... funds) {
        when(fundRepository.findByWishlistStatusAndDeletedFalse(WishlistStatus.FIXED))
                .thenReturn(List.of(funds));
    }

    private List<EventSnapshot> contributions(PocketInputAssembler.Assembled a) {
        return a.input().events().stream()
                .filter(e -> e.syntheticKind() == SyntheticKind.SAVINGS_CONTRIBUTION)
                .toList();
    }

    @Test
    @DisplayName("Датированная FIXED SAVINGS-копилка: взносы остаток/n в первые доходы месяцев")
    void datedFixedSavingsFund_reserved() {
        // Остаток 80 000 − 20 000 = 60 000; цель 10.08 → n = 5 (апр..авг), взнос 12 000
        TargetFund f = fund("Египет", 80_000, 20_000, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        fixedFunds(f);
        // Полное окно доходов: апрель имеет доход 15.04, дальше пусто → 1-е число
        when(eventRepository.findPlannedIncomeDates(eq(TODAY), any(), anyBoolean(), any()))
                .thenReturn(List.of(LocalDate.of(2026, 4, 15)));

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        List<EventSnapshot> contribs = contributions(a);
        assertThat(contribs).extracting(EventSnapshot::date).containsExactly(
                LocalDate.of(2026, 4, 15),
                LocalDate.of(2026, 5, 1),
                LocalDate.of(2026, 6, 1),
                LocalDate.of(2026, 7, 1),
                LocalDate.of(2026, 8, 1));
        assertThat(contribs).extracting(EventSnapshot::plannedAmount)
                .allSatisfy(x -> assertThat(x).isEqualByComparingTo("12000.00"));
        assertThat(contribs).allSatisfy(e -> assertThat(e.description()).isEqualTo("Египет"));
        assertThat(a.baselineRefs()).containsKey(SandboxRef.fund(f.getId()));
        assertThat(a.baselineRefs().get(SandboxRef.fund(f.getId()))).hasSize(5);
    }

    @Test
    @DisplayName("ANO-9 §3.3: у копилки НА СЧЕТЕ накопленное берётся с остатка счёта, а не из "
            + "собственного поля — иначе резервировались бы взносы на всю цель поверх уже отложенного")
    void fundOnAccount_reservesRemainderFromAccountBalance() {
        // Собственное поле копилки НУЛЕВОЕ (перевод в неё запрещён), а на счёте лежит 20 000.
        // Правильный остаток = 80 000 − 20 000 = 60 000 → взнос 12 000 × 5.
        // Если бы код читал getCurrentBalance(), остаток был бы 80 000 → взнос 16 000.
        TargetFund f = fund("Египет", 80_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        f.setAccountId(UUID.randomUUID());
        when(accountBalanceService.fundBalanceAt(f, TODAY)).thenReturn(BigDecimal.valueOf(20_000));
        fixedFunds(f);
        when(eventRepository.findPlannedIncomeDates(eq(TODAY), any(), anyBoolean(), any()))
                .thenReturn(List.of(LocalDate.of(2026, 4, 15)));

        List<EventSnapshot> contribs = contributions(assembler.build(MONTHS_6, TODAY));

        assertThat(contribs).hasSize(5);
        assertThat(contribs).extracting(EventSnapshot::plannedAmount)
                .allSatisfy(x -> assertThat(x).isEqualByComparingTo("12000.00"));
    }

    @Test
    @DisplayName("Срез 6, п. 3 (ANO-207): у цели плановые переводы вперёд — шаг 2а своих взносов не добавляет; "
            + "у цели без них — как раньше")
    void fundWithPlannedTransfers_notReservedTwice() {
        TargetFund planned = fund("Отпуск", 64_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        TargetFund old = fund("Египет", 80_000, 20_000, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        fixedFunds(planned, old);
        when(eventRepository.findFundIdsWithPlannedTransfersFrom(TODAY)).thenReturn(java.util.Set.of(planned.getId()));
        // Ревью #270: взносы цели — её строки в примерке; внесённый, прошедший и чужой перевод — не её.
        ru.selfin.backend.model.FinancialEvent ahead = transfer(planned, TODAY.plusDays(5), EventStatus.PLANNED);
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of(ahead,
                transfer(planned, TODAY, EventStatus.EXECUTED), transfer(planned, TODAY.minusDays(3), EventStatus.PLANNED),
                transfer(old, TODAY.plusDays(5), EventStatus.PLANNED)));

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(contributions(a)).hasSize(5)
                .allSatisfy(e -> assertThat(e.description()).isEqualTo("Египет"));
        assertThat(a.baselineRefs().get(SandboxRef.fund(planned.getId())))
                .extracting(EventSnapshot::id).containsExactly(ahead.getId());
        assertThat(a.plannedFunds()).contains(planned.getId(), old.getId());
    }

    @Test
    @DisplayName("Края §6: накоплено, протухшая цель, без даты, CREDIT, конвертирована — не резервируются")
    void edges_notReserved() {
        TargetFund saved = fund("Накоплено", 50_000, 50_000, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        TargetFund stale = fund("Протухла", 50_000, 0, LocalDate.of(2026, 3, 20), FundPurchaseType.SAVINGS);
        TargetFund past = fund("Прошлое", 50_000, 0, LocalDate.of(2025, 12, 1), FundPurchaseType.SAVINGS);
        TargetFund undated = fund("Доска", 80_000, 0, null, FundPurchaseType.SAVINGS);
        TargetFund credit = fund("Машина", 1_300_000, 0, LocalDate.of(2026, 9, 1), FundPurchaseType.CREDIT);
        TargetFund converted = fund("Конверт", 50_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        converted.setConvertedToFundId(UUID.randomUUID());
        fixedFunds(saved, stale, past, undated, credit, converted);

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(contributions(a)).isEmpty();
        assertThat(a.baselineRefs().keySet())
                .noneMatch(r -> r.type() == SandboxRef.RefType.FUND);
        // Р1: накопленная и с протухшим сроком — в плане ядра, держать по ним нечего; без срока,
        // кредит и сконвертированная — не в плане.
        assertThat(a.plannedFunds()).containsExactlyInAnyOrder(saved.getId(), stale.getId(), past.getId());
    }

    @Test
    @DisplayName("ANO-35: есть категории «основной доход» — горизонт считается только по ним")
    void horizonUsesOnlyPrimaryIncome_whenFlagged() {
        when(categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse()).thenReturn(true);
        assembler.build(new PocketScope(PocketScope.Type.NEXT_INCOME, null, null), TODAY);

        org.mockito.Mockito.verify(eventRepository).findPlannedIncomeDates(
                eq(TODAY), eq(TODAY.plusDays(92)), eq(true), any());
    }

    @Test
    @DisplayName("ANO-35: ни одной размеченной категории — прежнее поведение (любой доход)")
    void horizonUsesAnyIncome_whenNothingFlagged() {
        when(categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse()).thenReturn(false);
        assembler.build(new PocketScope(PocketScope.Type.NEXT_INCOME, null, null), TODAY);

        org.mockito.Mockito.verify(eventRepository).findPlannedIncomeDates(
                eq(TODAY), eq(TODAY.plusDays(92)), eq(false), any());
    }

    @Test
    @DisplayName("ANO-35: флаг стоит, но плановых доходов по нему нет — откат на любой доход")
    void horizonFallsBackToAnyIncome_whenPrimaryYieldsNothing() {
        when(categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse()).thenReturn(true);
        LocalDate any = LocalDate.of(2026, 3, 20);
        when(eventRepository.findPlannedIncomeDates(eq(TODAY), any(), eq(true), any()))
                .thenReturn(List.of());                 // по размеченным — пусто
        when(eventRepository.findPlannedIncomeDates(eq(TODAY), any(), eq(false), any()))
                .thenReturn(List.of(any));              // но доходы вообще есть

        var a = assembler.build(new PocketScope(PocketScope.Type.NEXT_INCOME, null, null), TODAY);

        // Горизонт заякорен реальным доходом, а не 30-дневным фолбэком с ложной подписью
        assertThat(a.input().horizonEnd()).isEqualTo(any);
        assertThat(a.input().fallbackKind())
                .isEqualTo(ru.selfin.backend.dto.pocket.FallbackKind.NONE);
    }

    @Test
    @DisplayName("ANO-35: даты доходов уезжают в Assembled — примерка кладёт взносы теми же днями")
    void incomeDates_exposedForSandbox() {
        LocalDate salary = LocalDate.of(2026, 4, 15);
        when(eventRepository.findPlannedIncomeDates(eq(TODAY), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                org.mockito.ArgumentMatchers.any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(List.of(salary));

        var a = assembler.build(MONTHS_6, TODAY);

        assertThat(a.incomeDates()).containsExactly(salary);
    }

    @Test
    @DisplayName("ANO-28: просрочка запрашивается строго ПОСЛЕ даты якоря дефолтного счёта (якорь её съел)")
    void overdue_queriedAfterCheckpointDate() {
        LocalDate cpDate = LocalDate.of(2026, 2, 10);
        ru.selfin.backend.model.Account defaultAccount = AccountFixtures.defaultAccount();
        ru.selfin.backend.model.BalanceCheckpoint cp = ru.selfin.backend.model.BalanceCheckpoint.builder()
                .id(UUID.randomUUID()).date(cpDate).amount(BigDecimal.valueOf(5000))
                .account(defaultAccount).build();
        when(accountBalanceService.defaultAccount()).thenReturn(Optional.of(defaultAccount));
        when(accountBalanceService.anchorAt(defaultAccount, TODAY)).thenReturn(Optional.of(cp));

        assembler.build(MONTHS_6, TODAY);

        org.mockito.Mockito.verify(eventRepository)
                .findOverdueMandatoryExpenses(eq(cpDate), eq(TODAY));
    }

    @Test
    @DisplayName("ANO-9: снимок счетов исключает id ДЕФОЛТНОГО счёта, чей чекпоинт стал якорём currentBalance "
            + "(якорь теперь ищется account-scoped через accountBalanceService.anchorAt, не глобально)")
    void accountsSnapshot_excludesDefaultAccountId() {
        LocalDate cpDate = LocalDate.of(2026, 2, 10);
        ru.selfin.backend.model.Account defaultAccount = AccountFixtures.defaultAccount();
        ru.selfin.backend.model.BalanceCheckpoint cp = ru.selfin.backend.model.BalanceCheckpoint.builder()
                .id(UUID.randomUUID()).date(cpDate).amount(BigDecimal.valueOf(5000))
                .account(defaultAccount).build();
        when(accountBalanceService.defaultAccount()).thenReturn(Optional.of(defaultAccount));
        when(accountBalanceService.anchorAt(defaultAccount, TODAY)).thenReturn(Optional.of(cp));

        assembler.build(MONTHS_6, TODAY);

        org.mockito.Mockito.verify(accountBalanceService).snapshot(eq(TODAY), eq(defaultAccount.getId()));
    }

    @Test
    @DisplayName("ANO-28: без якоря просрочка запрашивается с начала времён")
    void overdue_noCheckpoint_queriedFromEpoch() {
        assembler.build(MONTHS_6, TODAY);
        org.mockito.Mockito.verify(eventRepository)
                .findOverdueMandatoryExpenses(eq(LocalDate.of(2000, 1, 1)), eq(TODAY));
    }

    @Test
    @DisplayName("ANO-79: удержанное якорем спрашивается от ПРЕЖНЕГО якоря по день текущего включительно")
    void releasedOverdue_queriedBetweenPreviousAndCurrentAnchor() {
        LocalDate previous = LocalDate.of(2026, 1, 20);
        LocalDate current = LocalDate.of(2026, 2, 10);
        ru.selfin.backend.model.Account defaultAccount = AccountFixtures.defaultAccount();
        when(accountBalanceService.defaultAccount()).thenReturn(Optional.of(defaultAccount));
        when(accountBalanceService.anchorAt(defaultAccount, TODAY))
                .thenReturn(Optional.of(checkpoint(defaultAccount, current)));
        when(accountBalanceService.anchorAt(defaultAccount, current.minusDays(1)))
                .thenReturn(Optional.of(checkpoint(defaultAccount, previous)));

        assembler.build(MONTHS_6, TODAY);

        // (20.01, 11.02) = 20.01 < date ≤ 10.02 — ровно то, что снял с брони якорь 10.02
        org.mockito.Mockito.verify(eventRepository)
                .findOverdueMandatoryExpenses(eq(previous), eq(current.plusDays(1)));
    }

    @Test
    @DisplayName("ANO-79: прежнего якоря нет — удержано всё до текущего")
    void releasedOverdue_noPreviousAnchor_queriedFromEpoch() {
        LocalDate current = LocalDate.of(2026, 2, 10);
        ru.selfin.backend.model.Account defaultAccount = AccountFixtures.defaultAccount();
        when(accountBalanceService.defaultAccount()).thenReturn(Optional.of(defaultAccount));
        when(accountBalanceService.anchorAt(defaultAccount, TODAY))
                .thenReturn(Optional.of(checkpoint(defaultAccount, current)));

        assembler.build(MONTHS_6, TODAY);

        org.mockito.Mockito.verify(eventRepository)
                .findOverdueMandatoryExpenses(eq(LocalDate.of(2000, 1, 1)), eq(current.plusDays(1)));
    }

    @Test
    @DisplayName("ANO-79: якорь сегодняшним днём — верхняя граница сегодня, план сегодня не удержан")
    void releasedOverdue_anchorToday_upperBoundIsToday() {
        ru.selfin.backend.model.Account defaultAccount = AccountFixtures.defaultAccount();
        when(accountBalanceService.defaultAccount()).thenReturn(Optional.of(defaultAccount));
        when(accountBalanceService.anchorAt(defaultAccount, TODAY))
                .thenReturn(Optional.of(checkpoint(defaultAccount, TODAY)));

        assembler.build(MONTHS_6, TODAY);

        // Не TODAY.plusDays(1): план сегодняшнего дня не просрочка, его считает шаг 2 движка.
        org.mockito.Mockito.verify(eventRepository, org.mockito.Mockito.times(2))
                .findOverdueMandatoryExpenses(any(), eq(TODAY));
    }

    @Test
    @DisplayName("ANO-79: якоря нет — удерживать нечем, второго запроса не бывает")
    void releasedOverdue_noAnchor_notQueriedAtAll() {
        assembler.build(MONTHS_6, TODAY);
        org.mockito.Mockito.verify(eventRepository, org.mockito.Mockito.times(1))
                .findOverdueMandatoryExpenses(any(), any());
    }

    private static ru.selfin.backend.model.BalanceCheckpoint checkpoint(
            ru.selfin.backend.model.Account account, LocalDate date) {
        return ru.selfin.backend.model.BalanceCheckpoint.builder()
                .id(UUID.randomUUID()).date(date).amount(BigDecimal.valueOf(5000))
                .account(account).build();
    }

    @Test
    @DisplayName("ANO-9 Task 2.2: без чекпоинта вообще снимок счетов не исключает никого (null)")
    void accountsSnapshot_noCheckpoint_excludesNobody() {
        assembler.build(MONTHS_6, TODAY);
        org.mockito.Mockito.verify(accountBalanceService)
                .snapshot(eq(TODAY), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    @DisplayName("baselineRefs: датированное FIXED-событие-хотелка тоже операционально в baseline")
    void fixedDatedEvent_inBaselineRefs() {
        UUID id = UUID.randomUUID();
        EventSnapshot fixedEvent = new EventSnapshot(id, LocalDate.of(2026, 3, 20),
                ru.selfin.backend.model.enums.EventType.EXPENSE,
                ru.selfin.backend.model.EventKind.PLAN,
                ru.selfin.backend.model.enums.EventStatus.PLANNED,
                ru.selfin.backend.model.enums.Priority.LOW,
                BigDecimal.valueOf(8_500), null, WishlistStatus.FIXED, false, "Рюкзак");
        // Ассемблер строит снапшоты из FinancialEvent — подсовываем через маппинг не выйдет,
        // поэтому проверяем через реальный FinancialEvent
        ru.selfin.backend.model.FinancialEvent entity = ru.selfin.backend.model.FinancialEvent.builder()
                .id(id)
                .date(fixedEvent.date())
                .type(fixedEvent.type())
                .eventKind(fixedEvent.eventKind())
                .status(fixedEvent.status())
                .priority(fixedEvent.priority())
                .plannedAmount(fixedEvent.plannedAmount())
                .wishlistStatus(WishlistStatus.FIXED)
                .description("Рюкзак")
                .build();
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any()))
                .thenReturn(List.of(entity));

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(a.baselineRefs()).containsKey(SandboxRef.event(id));
    }

    @Test
    @DisplayName("Р1: прогноз по категориям — текущий месяц сверх плана по темпу, будущие — медиана минус план; та же сумма, что во входе ядра")
    void forecastByCategory_currentAndFutureMonths() {
        ru.selfin.backend.model.Category products = ru.selfin.backend.model.Category.builder()
                .id(UUID.randomUUID()).name("Продукты").build();
        when(categoryRepository.findAllByForecastEnabledTrueAndDeletedFalse()).thenReturn(List.of(products));
        when(predictionService.getStatsForCategory(products, PredictionService.HISTORY_WINDOW_MONTHS))
                .thenReturn(new ru.selfin.backend.dto.strategy.CategoryMonthStats(products.getId(), 6,
                        BigDecimal.valueOf(30_000), BigDecimal.valueOf(25_000), BigDecimal.valueOf(35_000)));
        when(eventRepository.findPlannedEventsByDateRange(any(), any())).thenReturn(List.of(
                ru.selfin.backend.model.FinancialEvent.builder().id(UUID.randomUUID())
                        .date(LocalDate.of(2026, 4, 10)).category(products)
                        .type(ru.selfin.backend.model.enums.EventType.EXPENSE)
                        .eventKind(ru.selfin.backend.model.EventKind.PLAN)
                        .plannedAmount(BigDecimal.valueOf(12_000)).deleted(false).build()));
        when(predictionService.forecastFromEvents(any(), any(), any())).thenReturn(new MonthlyForecastDto(List.of(
                new ru.selfin.backend.dto.CategoryForecastDto("Продукты", BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.valueOf(30_000), BigDecimal.valueOf(7_000), List.of()),
                new ru.selfin.backend.dto.CategoryForecastDto("Кафе", BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO, List.of())),
                BigDecimal.valueOf(7_000)));

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        java.time.YearMonth march = java.time.YearMonth.of(2026, 3);
        java.time.YearMonth april = java.time.YearMonth.of(2026, 4);
        java.time.YearMonth may = java.time.YearMonth.of(2026, 5);
        assertThat(a.forecastByCategory().get(march)).as("текущий месяц — без категорий, где сверх плана ноль")
                .containsOnlyKeys("Продукты");
        assertThat(a.forecastByCategory().get(march).get("Продукты")).isEqualByComparingTo("7000");
        assertThat(a.forecastByCategory().get(april).get("Продукты")).isEqualByComparingTo("18000");
        assertThat(a.forecastByCategory().get(may).get("Продукты")).isEqualByComparingTo("30000");
        assertThat(a.input().futureForecast().get(april)).as("ядро держит ту же сумму")
                .isEqualByComparingTo("18000");
        assertThat(a.input().unplannedForecast()).isEqualByComparingTo("7000");
    }

    // ── НЗ — копилка (срез 4, п. 7) ─────────────────────────────────────────

    private static TargetFund reserve(long keep, UUID accountId) {
        return TargetFund.builder().id(UUID.randomUUID()).name("НЗ").reserve(true)
                .targetAmount(BigDecimal.valueOf(keep)).accountId(accountId).build();
    }

    @Test
    @DisplayName("НЗ на основной карте — «Свободно» держит его «сколько держать»")
    void reserveOnCard_isTheBuffer() {
        when(fundRepository.findByReserveTrueAndDeletedFalse()).thenReturn(Optional.of(reserve(30_000, null)));

        assertThat(assembler.build(MONTHS_6, TODAY).input().bufferAmount()).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("НЗ на своём счёте — с карт ничего не держится: НЗ — остаток счёта")
    void reserveOnAccount_holdsNothingOnCards() {
        when(fundRepository.findByReserveTrueAndDeletedFalse())
                .thenReturn(Optional.of(reserve(30_000, UUID.randomUUID())));

        assertThat(assembler.build(MONTHS_6, TODAY).input().bufferAmount()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("НЗ без суммы или без НЗ — ноль")
    void noReserve_zero() {
        assertThat(assembler.build(MONTHS_6, TODAY).input().bufferAmount()).isEqualByComparingTo("0");
        when(fundRepository.findByReserveTrueAndDeletedFalse()).thenReturn(Optional.of(
                TargetFund.builder().id(UUID.randomUUID()).name("НЗ").reserve(true).build()));
        assertThat(assembler.build(MONTHS_6, TODAY).input().bufferAmount()).isEqualByComparingTo("0");
    }

    // ── Сбой продления: недописанные строки серий считаются в памяти (спека 2026-12-18) ──

    private static ru.selfin.backend.model.FinancialEvent unsaved(LocalDate date, ru.selfin.backend.model.enums.EventType type,
                                                                  long amount, ru.selfin.backend.model.Category category) {
        return ru.selfin.backend.model.FinancialEvent.builder().date(date).type(type)
                .eventKind(ru.selfin.backend.model.EventKind.PLAN).status(EventStatus.PLANNED)
                .priority(ru.selfin.backend.model.enums.Priority.HIGH).plannedAmount(BigDecimal.valueOf(amount))
                .category(category).build();
    }

    private void extendFails(ru.selfin.backend.model.FinancialEvent... rows) {
        org.mockito.Mockito.doThrow(new IllegalStateException("сбой продления"))
                .when(recurringRuleService).extendIndefiniteRules(any());
        when(recurringRuleService.unsavedOccurrences(any())).thenReturn(List.of(rows));
    }

    @Test
    @DisplayName("Продление удалось — в памяти ничего не считается")
    void extendOk_nothingCountedInMemory() {
        assembler.build(MONTHS_6, TODAY);

        org.mockito.Mockito.verify(recurringRuleService, org.mockito.Mockito.never()).unsavedOccurrences(any());
    }

    @Test
    @DisplayName("Сбой продления: недописанный платёж серии — в пути денег, за концом остатка — нет")
    void extendFailure_unsavedRowInTrajectory() {
        extendFails(unsaved(LocalDate.of(2026, 5, 15), ru.selfin.backend.model.enums.EventType.EXPENSE, 1_000, null),
                unsaved(LocalDate.of(2026, 12, 15), ru.selfin.backend.model.enums.EventType.EXPENSE, 2_000, null));

        List<EventSnapshot> events = assembler.build(MONTHS_6, TODAY).input().events();

        assertThat(events).extracting(EventSnapshot::date).containsExactly(LocalDate.of(2026, 5, 15));
        assertThat(events.get(0).plannedAmount()).isEqualByComparingTo("1000");
        assertThat(events.get(0).id()).as("строки в базе нет — и id нет, как у синтетики").isNull();
    }

    @Test
    @DisplayName("Сбой продления: перевод серии в памяти — строка цели в примерке, как записанный (ревью субагентом)")
    void extendFailure_unsavedTransferInGoalRefs() {
        TargetFund goal = fund("Отпуск", 64_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        fixedFunds(goal);
        when(eventRepository.findFundIdsWithPlannedTransfersFrom(TODAY)).thenReturn(java.util.Set.of(goal.getId()));
        ru.selfin.backend.model.FinancialEvent saved = transfer(goal, TODAY.plusDays(5), EventStatus.PLANNED);
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of(saved));
        ru.selfin.backend.model.FinancialEvent inMemory = transfer(goal, LocalDate.of(2026, 7, 5), EventStatus.PLANNED);
        extendFails(inMemory);

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(a.baselineRefs().get(SandboxRef.fund(goal.getId()))).extracting(EventSnapshot::id)
                .containsExactly(saved.getId(), inMemory.getId());
    }

    @Test
    @DisplayName("Сбой продления: цель, чьи переводы остались только в памяти, своих взносов не получает (ревью Codex на #303)")
    void extendFailure_goalWithOnlyUnsavedTransfers_notReservedTwice() {
        TargetFund goal = fund("Отпуск", 64_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        fixedFunds(goal);
        ru.selfin.backend.model.FinancialEvent past = transfer(goal, TODAY.minusDays(1), EventStatus.PLANNED);
        ru.selfin.backend.model.FinancialEvent ahead = transfer(goal, LocalDate.of(2026, 4, 5), EventStatus.PLANNED);
        extendFails(past, ahead);

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(contributions(a)).isEmpty();
        assertThat(a.baselineRefs().get(SandboxRef.fund(goal.getId()))).extracting(EventSnapshot::id)
                .containsExactly(ahead.getId());
    }

    @Test
    @DisplayName("Сбой продления: прошедший перевод в памяти цель взносами не считает — как запрос (ревью Codex на #303)")
    void extendFailure_pastUnsavedTransfer_doesNotMarkGoal() {
        TargetFund goal = fund("Отпуск", 64_000, 0, LocalDate.of(2026, 8, 10), FundPurchaseType.SAVINGS);
        fixedFunds(goal);
        extendFails(transfer(goal, TODAY.minusDays(1), EventStatus.PLANNED));

        assertThat(contributions(assembler.build(MONTHS_6, TODAY))).hasSize(5);
    }

    @Test
    @DisplayName("Сбой продления: доход серии в памяти ставит горизонт «до дохода»; расход и сегодняшний доход — нет")
    void extendFailure_unsavedIncomeAnchorsHorizon() {
        extendFails(unsaved(TODAY, ru.selfin.backend.model.enums.EventType.INCOME, 50_000, null),
                unsaved(LocalDate.of(2026, 3, 10), ru.selfin.backend.model.enums.EventType.EXPENSE, 3_000, null),
                unsaved(LocalDate.of(2026, 3, 20), ru.selfin.backend.model.enums.EventType.INCOME, 50_000, null));

        PocketInputAssembler.Assembled a = assembler.build(PocketScope.parse(null), TODAY);

        assertThat(a.input().horizonEnd()).isEqualTo(LocalDate.of(2026, 3, 20));
        assertThat(a.input().fallbackKind()).isEqualTo(ru.selfin.backend.dto.pocket.FallbackKind.NONE);
    }

    @Test
    @DisplayName("Сбой продления: доход в памяти не из «основного» при размеченных — не горизонт (ANO-35)")
    void extendFailure_unsavedIncomeKeepsPrimaryFilter() {
        when(categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse()).thenReturn(true);
        var salary = ru.selfin.backend.model.Category.builder().id(UUID.randomUUID()).primaryIncome(true).build();
        var archived = ru.selfin.backend.model.Category.builder().id(UUID.randomUUID()).primaryIncome(true).deleted(true).build();
        var refund = ru.selfin.backend.model.Category.builder().id(UUID.randomUUID()).build();
        extendFails(unsaved(LocalDate.of(2026, 3, 20), ru.selfin.backend.model.enums.EventType.INCOME, 6_400, refund),
                unsaved(LocalDate.of(2026, 3, 22), ru.selfin.backend.model.enums.EventType.INCOME, 9_000, archived),
                unsaved(LocalDate.of(2026, 3, 25), ru.selfin.backend.model.enums.EventType.INCOME, 50_000, salary));

        assertThat(assembler.build(PocketScope.parse(null), TODAY).input().horizonEnd())
                .isEqualTo(LocalDate.of(2026, 3, 25));
    }

    @Test
    @DisplayName("Сбой продления: доход серии в памяти — день взноса в цель")
    void extendFailure_unsavedIncomeIsContributionDay() {
        extendFails(unsaved(LocalDate.of(2026, 7, 10), ru.selfin.backend.model.enums.EventType.INCOME, 50_000, null));

        assertThat(assembler.build(MONTHS_6, TODAY).incomeDates()).containsExactly(LocalDate.of(2026, 7, 10));
    }

    @Test
    @DisplayName("Сбой продления: план серии в памяти текущего месяца — в прогнозе по темпу")
    void extendFailure_unsavedRowInCurrentMonthForecast() {
        ru.selfin.backend.model.FinancialEvent row =
                unsaved(LocalDate.of(2026, 3, 15), ru.selfin.backend.model.enums.EventType.EXPENSE, 4_000, null);
        extendFails(row);

        assembler.build(MONTHS_6, TODAY);

        org.mockito.Mockito.verify(predictionService)
                .forecastFromEvents(org.mockito.ArgumentMatchers.argThat(l -> l.contains(row)), any(), eq(TODAY));
    }

    @Test
    @DisplayName("Сбой продления: план серии в памяти — в плане месяца прогноза, трата не дважды")
    void extendFailure_unsavedPlanCountsInForecast() {
        ru.selfin.backend.model.Category products = ru.selfin.backend.model.Category.builder()
                .id(UUID.randomUUID()).name("Продукты").build();
        when(categoryRepository.findAllByForecastEnabledTrueAndDeletedFalse()).thenReturn(List.of(products));
        when(predictionService.getStatsForCategory(products, PredictionService.HISTORY_WINDOW_MONTHS))
                .thenReturn(new ru.selfin.backend.dto.strategy.CategoryMonthStats(products.getId(), 6,
                        BigDecimal.valueOf(30_000), BigDecimal.valueOf(25_000), BigDecimal.valueOf(35_000)));
        extendFails(unsaved(LocalDate.of(2026, 5, 10), ru.selfin.backend.model.enums.EventType.EXPENSE, 12_000, products));

        PocketInputAssembler.Assembled a = assembler.build(MONTHS_6, TODAY);

        assertThat(a.input().futureForecast().get(java.time.YearMonth.of(2026, 5))).isEqualByComparingTo("18000");
    }
}
