package ru.selfin.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import ru.selfin.backend.dto.wishlist.SandboxFixRequestDto;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.*;
import ru.selfin.backend.model.enums.*;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FundTransactionRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.TargetFundRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WishlistConversionServiceTest {

    private final FinancialEventRepository eventRepo = mock(FinancialEventRepository.class);
    private final TargetFundRepository fundRepo = mock(TargetFundRepository.class);
    private final RecurringRuleService recurringRuleService = mock(RecurringRuleService.class);
    private final CategoryRepository categoryRepo = mock(CategoryRepository.class);
    /** Настоящий сервис поверх моков: правило «сколько уже накоплено» (ANO-9 §3.3) в fixFund
     *  проверяемое, а не подменённое — именно его подмена молча усыхала цель. */
    private final ru.selfin.backend.repository.AccountRepository accountRepo =
            mock(ru.selfin.backend.repository.AccountRepository.class);
    private final ru.selfin.backend.repository.BalanceCheckpointRepository checkpointRepo =
            mock(ru.selfin.backend.repository.BalanceCheckpointRepository.class);
    private final GoalContributionService contributions = mock(GoalContributionService.class);
    /** Настоящий сервис графика поверх моков: проверяется, какое правило он заводит и на какую копилку. */
    private final WishlistConversionService service =
            new WishlistConversionService(eventRepo, fundRepo,
                    new CreditPaymentService(eventRepo, recurringRuleService,
                            new CategoryService(categoryRepo, eventRepo, mock(AccountService.class), Clock.systemDefaultZone()), Clock.systemDefaultZone()), contributions,
                    new AccountBalanceService(accountRepo, checkpointRepo, eventRepo, mock(FundTransactionRepository.class), org.mockito.Mockito.mock(ru.selfin.backend.repository.FundAccountLinkRepository.class)),
                    Clock.systemDefaultZone());

    private FinancialEvent openWishlist(UUID id) {
        Category cat = Category.builder().id(UUID.randomUUID()).name("Прочее").build();
        return FinancialEvent.builder().id(id).priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.OPEN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("150000"))
                .date(LocalDate.now().plusMonths(6)).description("Ноут").build();
    }

    // ====== ANO-34 §1: фиксация переносит параметры примерки ======

    /**
     * «Сегодня» зафиксировано на 31-е намеренно: раскладка календарно-зависима,
     * и на последнем дне месяца ломались прежние тесты кармашка.
     */
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 31);

    private TargetFund openSavings(UUID id, String target, String balance) {
        return TargetFund.builder()
                .id(id).name("Горнолыжка")
                .targetAmount(new BigDecimal(target))
                .currentBalance(new BigDecimal(balance))
                .targetDate(LocalDate.of(2026, 12, 31))
                .purchaseType(FundPurchaseType.SAVINGS)
                .wishlistStatus(WishlistStatus.OPEN)
                .build();
    }

    private void stubEventSave() {
        when(eventRepo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private void stubFundSave() {
        when(fundRepo.save(any())).thenAnswer(i -> {
            TargetFund f = i.getArgument(0);
            if (f.getId() == null) f.setId(UUID.randomUUID());
            return f;
        });
    }

    @Test
    void fix_wishlistWithoutStretch_writesTweakedAmountAndDate_keepsItAWishlist() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);       // 150000, +6 месяцев
        Category originalCategory = src.getCategory();
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        stubEventSave();

        LocalDate tweaked = LocalDate.of(2026, 4, 15);
        var resp = service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("175000"), tweaked, 0, null, null, null), TODAY);

        assertThat(src.getPlannedAmount()).isEqualByComparingTo("175000");
        assertThat(src.getDate()).isEqualTo(tweaked);
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        // Хотелка обязана остаться LOW-хотелкой своей категории: иначе выпадет
        // из wishlist-выборок и следующий PATCH статуса вернёт 400.
        assertThat(src.getPriority()).isEqualTo(Priority.LOW);
        assertThat(src.getCategory()).isSameAs(originalCategory);
        assertThat(resp.artifactKind()).isEqualTo("EVENT_PARAMS");
        assertThat(resp.convertedTo()).isNull();
        verify(fundRepo, never()).save(any());
    }

    @Test
    void fix_wishlistWithStretch_createsFundWithTweakedAmount_andDateFromSlider() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);       // исходные 150000
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        stubEventSave();
        stubFundSave();

        var resp = service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("175000"), LocalDate.of(2026, 12, 1), 3, null, null, null), TODAY);

        ArgumentCaptor<TargetFund> cap = ArgumentCaptor.forClass(TargetFund.class);
        verify(fundRepo).save(cap.capture());
        // Раньше сюда уезжала исходная сумма события, а не подкрученная в примерке
        assertThat(cap.getValue().getTargetAmount()).isEqualByComparingTo("175000");
        // Дата цели выводится из ползунка: последний день месяца последнего взноса
        assertThat(cap.getValue().getTargetDate()).isEqualTo(LocalDate.of(2026, 4, 30));
        // Обратимость правила: резерв §6 воспроизведёт ровно ту же растяжку
        assertThat(SandboxLayout.maxStretchMonths(TODAY, cap.getValue().getTargetDate())).isEqualTo(3);
        assertThat(resp.convertedTo().kind()).isEqualTo("FUND");
        assertThat(src.getConvertedToFundId()).isNotNull();
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        // Без способа — как до среза 6: растянутая хотелка взносов планом не ставит.
        verifyNoInteractions(contributions);
    }

    @Test
    void fix_savings_targetAmountAddsCurrentBalance() {
        // В примерке amount копилки — ОСТАТОК. Накопленные 20000 обязаны уцелеть:
        // «докопить ещё 60000» → цель 80000, а не 60000 (решение Кирилла 2026-07-31).
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "20000");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();

        service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("60000"), null, 2, null, null, null), TODAY);

        assertThat(src.getTargetAmount()).isEqualByComparingTo("80000");
        assertThat(src.getCurrentBalance()).isEqualByComparingTo("20000");
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
    }

    @Test
    void fix_savingsOnAccount_targetAmountAddsAccountBalance_notStoredZero() {
        // ANO-9 §3.3: у копилки НА СЧЕТЕ собственное поле навсегда нулевое (перевод запрещён),
        // а примерка вычла реальный остаток счёта. Если fixFund прибавит сохранённый ноль,
        // цель усохнет на этот остаток при КАЖДОЙ фиксации: 1 000 000 → 700 000 → 400 000.
        UUID id = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TargetFund src = openSavings(id, "1000000", "0");
        src.setAccountId(accountId);
        ru.selfin.backend.model.Account deposit = ru.selfin.backend.testsupport.AccountFixtures
                .account(ru.selfin.backend.model.enums.AccountKind.DEPOSIT, true)
                .id(accountId).build();
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        when(accountRepo.findById(accountId)).thenReturn(Optional.of(deposit));
        when(checkpointRepo.findLatestForAccountAt(accountId, TODAY)).thenReturn(Optional.of(
                ru.selfin.backend.model.BalanceCheckpoint.builder().id(UUID.randomUUID())
                        .date(TODAY.minusDays(5)).amount(new BigDecimal("300000"))
                        .account(deposit).build()));
        stubFundSave();

        service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("700000"), null, 2, null, null, null), TODAY);

        // 700 000 (докопить) + 300 000 (уже лежит на счёте) = 1 000 000, цель не сдвинулась
        assertThat(src.getTargetAmount()).isEqualByComparingTo("1000000");
    }

    @Test
    void fix_savings_sliderBeatsDateField() {
        // Ползунок главнее поля даты: иначе «растянуть на меньше» невыразимо,
        // потому что резерв §6 всегда размазывает остаток ровно до targetDate.
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "20000");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();

        service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("60000"), LocalDate.of(2026, 11, 20), 2, null, null, null), TODAY);

        assertThat(src.getTargetDate()).isEqualTo(LocalDate.of(2026, 3, 31));
        assertThat(SandboxLayout.maxStretchMonths(TODAY, src.getTargetDate())).isEqualTo(2);
    }

    @Test
    void fix_savingsWithoutStretch_usesGivenDate() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "20000");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();

        service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("60000"), LocalDate.of(2026, 11, 20), 0, null, null, null), TODAY);

        assertThat(src.getTargetDate()).isEqualTo(LocalDate.of(2026, 11, 20));
    }

    @Test
    void fix_creditKeepsRateAndTerm() {
        UUID id = UUID.randomUUID();
        TargetFund src = TargetFund.builder()
                .id(id).name("Машина")
                .purchaseType(FundPurchaseType.CREDIT).wishlistStatus(WishlistStatus.OPEN)
                .targetAmount(new BigDecimal("2000000")).currentBalance(BigDecimal.ZERO)
                .targetDate(LocalDate.of(2026, 6, 30))
                .creditRate(new BigDecimal("16.5")).creditTermMonths(60).build();
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();
        UUID ruleId = UUID.randomUUID();
        when(recurringRuleService.createFromDto(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RecurringRuleService.CreateResult(
                        RecurringRule.builder().id(ruleId).build(), java.util.List.of()));

        var resp = service.applyAndFix(id, new SandboxFixRequestDto(
                "CREDIT", new BigDecimal("2200000"), LocalDate.of(2026, 7, 31), 0,
                new BigDecimal("18.0"), 48, null), TODAY);

        assertThat(src.getTargetAmount()).isEqualByComparingTo("2200000");
        assertThat(src.getCreditRate()).isEqualByComparingTo("18.0");
        assertThat(src.getCreditTermMonths()).isEqualTo(48);
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        // Р2-Б (ANO-40): фиксация кредита в примерке ставит график по подкрученным ставке и сроку.
        assertThat(resp.recurringRuleId()).isEqualTo(ruleId);
        verify(recurringRuleService).createFromDto(any(), any(), any(), eq(Priority.HIGH), any(), eq(id), any(), any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("Р2-Б: фиксация кредита без ставки — 400 до любой записи, а не FIXED без графика")
    void fix_creditWithoutRate_throws400_andSavesNothing() {
        UUID id = UUID.randomUUID();
        TargetFund src = TargetFund.builder()
                .id(id).name("Машина")
                .purchaseType(FundPurchaseType.CREDIT).wishlistStatus(WishlistStatus.OPEN)
                .targetAmount(new BigDecimal("2000000")).currentBalance(BigDecimal.ZERO)
                .targetDate(LocalDate.of(2026, 6, 30)).creditTermMonths(60).build();
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));

        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "CREDIT", new BigDecimal("2000000"), LocalDate.of(2026, 7, 31), 0, null, 60, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex)
                        .getStatusCode().value()).isEqualTo(400));
        verify(fundRepo, never()).save(any());
        verify(recurringRuleService, never()).createFromDto(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void fix_pastOrMissingDateWithoutStretch_throws400_andSavesNothing() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));

        // Дата в прошлом: событие не попало бы в резерв (date > asOfDate) — тот же
        // невидимый финал, ради которого задача и заведена.
        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("1000"), TODAY.minusDays(1), 0, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex)
                        .getStatusCode().value()).isEqualTo(400));

        // Сегодняшняя дата тоже не годится: нужен строго будущий день
        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("1000"), TODAY, 0, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("1000"), null, 0, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        verify(eventRepo, never()).save(any());
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.OPEN);
    }

    @Test
    void fix_alreadyConverted_throws409() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        src.setConvertedToFundId(UUID.randomUUID());
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));

        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "WISHLIST", new BigDecimal("1000"), TODAY.plusMonths(1), 0, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex)
                        .getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void fix_unknownSourceKindOrHugeStretch_throws400() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "NONSENSE", new BigDecimal("1000"), TODAY.plusMonths(1), 0, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex)
                        .getStatusCode().value()).isEqualTo(400));

        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("1000"), null, 61, null, null, null), TODAY))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        verify(eventRepo, never()).save(any());
        verify(fundRepo, never()).save(any());
    }

    @Test
    void fix_notFound_throws404() {
        UUID id = UUID.randomUUID();
        when(fundRepo.findById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.applyAndFix(id, new SandboxFixRequestDto(
                "SAVINGS", new BigDecimal("1000"), TODAY.plusMonths(1), 0, null, null, null), TODAY))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ====== Срез 6, п. 4: способ «Решить» — разом, копить, частями ======

    private static final LocalDate PURCHASE = LocalDate.now().plusMonths(1).withDayOfMonth(10);

    private SandboxFixRequestDto byMethod(String kind, String amount, LocalDate date, int stretch,
                                          String rate, Integer term, SandboxFixRequestDto.Method method) {
        return new SandboxFixRequestDto(kind, new BigDecimal(amount), date, stretch,
                rate != null ? new BigDecimal(rate) : null, term, method);
    }

    /** Платёж, с которым график кредита заведён: сумма правила — аргумент createFromDto. */
    private BigDecimal scheduledPayment() {
        ArgumentCaptor<BigDecimal> pmt = ArgumentCaptor.forClass(BigDecimal.class);
        verify(recurringRuleService).createFromDto(any(), eq(EventType.EXPENSE), pmt.capture(), eq(Priority.HIGH),
                any(), any(), any(), any());
        return pmt.getValue();
    }

    private void stubRule() {
        when(recurringRuleService.createFromDto(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RecurringRuleService.CreateResult(
                        RecurringRule.builder().id(UUID.randomUUID()).build(), java.util.List.of()));
    }

    private static void assert400(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> assertThat(((org.springframework.web.server.ResponseStatusException) ex)
                        .getStatusCode().value()).isEqualTo(400));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("разом: хотелка — трата на дату, растяжка не заводит копилку")
    void fixOnce_wishlist_isSpendOnDate_evenWithStretch() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        stubEventSave();

        var resp = service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 3, null, null,
                SandboxFixRequestDto.Method.ONCE), TODAY);

        assertThat(resp.artifactKind()).isEqualTo("EVENT_PARAMS");
        assertThat(src.getDate()).isEqualTo(PURCHASE);
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        verify(fundRepo, never()).save(any());
        verifyNoInteractions(contributions);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("копить: хотелка — цель к дате с взносами планом, хотелка решена")
    void fixSave_wishlist_createsGoalWithContributions() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        stubEventSave();
        stubFundSave();

        var resp = service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 0, null, null,
                SandboxFixRequestDto.Method.SAVE), TODAY);

        ArgumentCaptor<TargetFund> cap = ArgumentCaptor.forClass(TargetFund.class);
        verify(fundRepo).save(cap.capture());
        TargetFund goal = cap.getValue();
        assertThat(goal.getPurchaseType()).isEqualTo(FundPurchaseType.SAVINGS);
        assertThat(goal.getTargetAmount()).isEqualByComparingTo("30000");
        assertThat(goal.getTargetDate()).isEqualTo(PURCHASE);
        verify(contributions).schedule(goal);
        assertThat(src.getConvertedToFundId()).isEqualTo(goal.getId());
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        assertThat(resp.artifactKind()).isEqualTo("FUND");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("копить: растяжка задаёт срок цели")
    void fixSave_wishlist_stretchSetsTarget() {
        UUID id = UUID.randomUUID();
        when(eventRepo.findById(id)).thenReturn(Optional.of(openWishlist(id)));
        stubEventSave();
        stubFundSave();

        service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 3, null, null,
                SandboxFixRequestDto.Method.SAVE), TODAY);

        ArgumentCaptor<TargetFund> cap = ArgumentCaptor.forClass(TargetFund.class);
        verify(fundRepo).save(cap.capture());
        assertThat(cap.getValue().getTargetDate()).isEqualTo(LocalDate.of(2026, 4, 30));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0} % → {1}")
    @CsvSource({"18, 2750.40", "0, 2500.00"})
    @org.junit.jupiter.api.DisplayName("частями: хотелка — копилка-кредит с графиком бронью; 30 000 на 12 мес.")
    void fixParts_wishlist_createsCreditWithSchedule(String rate, String pmt) {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        stubEventSave();
        stubFundSave();
        stubRule();

        var resp = service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 3, rate, 12,
                SandboxFixRequestDto.Method.PARTS), TODAY);

        ArgumentCaptor<TargetFund> cap = ArgumentCaptor.forClass(TargetFund.class);
        verify(fundRepo).save(cap.capture());
        TargetFund credit = cap.getValue();
        assertThat(credit.getPurchaseType()).isEqualTo(FundPurchaseType.CREDIT);
        assertThat(credit.getTargetDate()).as("дата покупки — из поля даты, растяжка не в счёт").isEqualTo(PURCHASE);
        assertThat(credit.getCreditRate()).isEqualByComparingTo(rate);
        assertThat(credit.getCreditTermMonths()).isEqualTo(12);
        assertThat(scheduledPayment()).isEqualByComparingTo(pmt);
        assertThat(src.getConvertedToFundId()).isEqualTo(credit.getId());
        assertThat(resp.artifactKind()).isEqualTo("FUND_WITH_CREDIT");
        assertThat(resp.recurringRuleId()).isNotNull();
        verify(contributions, never()).schedule(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("частями без ставки или срока — 400 до любой записи")
    void fixParts_withoutRateOrTerm_throws400_savesNothing() {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));

        assert400(() -> service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 0, null, 12,
                SandboxFixRequestDto.Method.PARTS), TODAY));
        assert400(() -> service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 0, "18", null,
                SandboxFixRequestDto.Method.PARTS), TODAY));

        verify(eventRepo, never()).save(any());
        verify(fundRepo, never()).save(any());
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.OPEN);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = SandboxFixRequestDto.Method.class, names = {"ONCE", "PARTS"})
    @org.junit.jupiter.api.DisplayName("п. 5: разом и частями без даты, с сегодняшней или прошедшей — 400, растяжка дату не заменяет")
    void fixOnceOrParts_dateFromTomorrow(SandboxFixRequestDto.Method method) {
        UUID id = UUID.randomUUID();
        FinancialEvent src = openWishlist(id);
        TargetFund fund = openSavings(UUID.randomUUID(), "80000", "0");
        when(eventRepo.findById(id)).thenReturn(Optional.of(src));
        when(fundRepo.findById(fund.getId())).thenReturn(Optional.of(fund));

        for (LocalDate bad : java.util.Arrays.asList(null, TODAY, TODAY.minusDays(1))) {
            assert400(() -> service.applyAndFix(id, byMethod("WISHLIST", "30000", bad, 3, "0", 12, method), TODAY));
            assert400(() -> service.applyAndFix(fund.getId(), byMethod("SAVINGS", "30000", bad, 3, "0", 12, method), TODAY));
        }

        verify(eventRepo, never()).save(any());
        verify(fundRepo, never()).save(any());
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.OPEN);
        assertThat(fund.getWishlistStatus()).isEqualTo(WishlistStatus.OPEN);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("копить: кредит-хотелка становится целью, график снят, взносы поставлены")
    void fixSave_creditFund_becomesGoalWithContributions() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "0");
        src.setPurchaseType(FundPurchaseType.CREDIT);
        src.setCreditRate(new BigDecimal("12"));
        src.setCreditTermMonths(12);
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();
        when(contributions.canSchedule(src)).thenReturn(true);
        UUID oldRule = UUID.randomUUID();
        when(eventRepo.findCreditPaymentRuleIds(id)).thenReturn(java.util.List.of(oldRule));

        service.applyAndFix(id, byMethod("SAVINGS", "80000", PURCHASE, 0, null, null,
                SandboxFixRequestDto.Method.SAVE), TODAY);

        assertThat(src.getPurchaseType()).isEqualTo(FundPurchaseType.SAVINGS);
        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        verify(eventRepo).findFirstByRecurringRuleIdAndDeletedFalseAndStatusAndDateGreaterThanEqualOrderByDateAsc(
                eq(oldRule), eq(EventStatus.PLANNED), any());
        verify(contributions).schedule(src);
        verify(recurringRuleService, never()).createFromDto(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("копить: цель на основной карте взносов не принимает — решена без них, не 400")
    void fixSave_goalOnMainCard_fixedWithoutContributions() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "0");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();
        when(contributions.canSchedule(src)).thenReturn(false);

        service.applyAndFix(id, byMethod("SAVINGS", "80000", PURCHASE, 0, null, null,
                SandboxFixRequestDto.Method.SAVE), TODAY);

        assertThat(src.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);
        verify(contributions, never()).schedule(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("разом: цель — на дату, взносы сняты, растяжка дату не задаёт")
    void fixOnce_fund_dropsContributions() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "0");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();

        service.applyAndFix(id, byMethod("SAVINGS", "80000", PURCHASE, 3, null, null,
                SandboxFixRequestDto.Method.ONCE), TODAY);

        assertThat(src.getTargetDate()).isEqualTo(PURCHASE);
        assertThat(src.getPurchaseType()).isEqualTo(FundPurchaseType.SAVINGS);
        verify(contributions).unschedule(id);
        verify(contributions, never()).schedule(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("частями: цель-хотелка становится кредитом со ставкой 0 — платёж сумма на срок")
    void fixParts_savingsFund_becomesCreditZeroRate() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "30000", "0");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();
        stubRule();

        var resp = service.applyAndFix(id, byMethod("SAVINGS", "30000", PURCHASE, 0, "0", 12,
                SandboxFixRequestDto.Method.PARTS), TODAY);

        assertThat(src.getPurchaseType()).isEqualTo(FundPurchaseType.CREDIT);
        assertThat(src.getCreditRate()).isEqualByComparingTo("0");
        assertThat(src.getCreditTermMonths()).isEqualTo(12);
        assertThat(scheduledPayment()).isEqualByComparingTo("2500.00");
        assertThat(resp.recurringRuleId()).isNotNull();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("ревью PR 2: частями из копилки с накопленным — кредит на остаток с экрана, накопленное — первый взнос")
    void fixParts_fundWithSavings_loanIsRemaining() {
        UUID id = UUID.randomUUID();
        TargetFund src = openSavings(id, "80000", "20000");
        when(fundRepo.findById(id)).thenReturn(Optional.of(src));
        stubFundSave();
        stubRule();

        service.applyAndFix(id, byMethod("SAVINGS", "60000", PURCHASE, 0, "0", 12,
                SandboxFixRequestDto.Method.PARTS), TODAY);

        assertThat(src.getTargetAmount()).isEqualByComparingTo("60000");
        assertThat(scheduledPayment()).isEqualByComparingTo("5000.00");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("ревью PR 2: растяжка больше 60 у «частями» не в счёт — не 400")
    void fixParts_hugeStretchIgnored() {
        UUID id = UUID.randomUUID();
        when(eventRepo.findById(id)).thenReturn(Optional.of(openWishlist(id)));
        stubEventSave();
        stubFundSave();
        stubRule();

        var resp = service.applyAndFix(id, byMethod("WISHLIST", "30000", PURCHASE, 61, "18", 12,
                SandboxFixRequestDto.Method.PARTS), TODAY);

        assertThat(resp.artifactKind()).isEqualTo("FUND_WITH_CREDIT");
    }
}
