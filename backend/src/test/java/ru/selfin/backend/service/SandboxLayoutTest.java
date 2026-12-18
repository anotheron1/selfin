package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.dto.pocket.EventSnapshot;
import ru.selfin.backend.dto.pocket.SyntheticKind;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Табличные тесты раскладки «item → дневные события» (спека sandbox §5).
 * Фикстура: asOf = 2026-07-18; плановые доходы 28.07, 15.08, 28.08, 15.09.
 */
class SandboxLayoutTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 7, 18);
    private static final List<LocalDate> INCOMES = List.of(
            LocalDate.of(2026, 7, 28),
            LocalDate.of(2026, 8, 15),
            LocalDate.of(2026, 8, 28),
            LocalDate.of(2026, 9, 15));

    // ── maxStretchMonths ────────────────────────────────────────────────────

    @Test
    @DisplayName("maxStretchMonths: след. месяц..месяц цели включительно")
    void maxStretchMonths_countsFollowingToTargetMonth() {
        assertThat(SandboxLayout.maxStretchMonths(AS_OF, LocalDate.of(2026, 12, 14))).isEqualTo(5);
        assertThat(SandboxLayout.maxStretchMonths(AS_OF, LocalDate.of(2026, 8, 10))).isEqualTo(1);
    }

    @Test
    @DisplayName("maxStretchMonths: цель в текущем месяце или прошлом → ≤ 0")
    void maxStretchMonths_currentOrPastMonth_notPositive() {
        assertThat(SandboxLayout.maxStretchMonths(AS_OF, LocalDate.of(2026, 7, 25))).isZero();
        assertThat(SandboxLayout.maxStretchMonths(AS_OF, LocalDate.of(2026, 6, 10))).isLessThan(0);
    }

    // ── layoutSavings ───────────────────────────────────────────────────────

    @Test
    @DisplayName("savings n=max: день = первый доход месяца; без дохода — 1-е число")
    void savings_fullStretch_daysFollowFirstIncome() {
        List<EventSnapshot> out = SandboxLayout.layoutSavings("Горнолыжка",
                new BigDecimal("80000.00"), LocalDate.of(2026, 12, 14), 5, AS_OF, INCOMES,
                SyntheticKind.SAVINGS_CONTRIBUTION);

        assertThat(out).extracting(EventSnapshot::date).containsExactly(
                LocalDate.of(2026, 8, 15),   // первый доход августа
                LocalDate.of(2026, 9, 15),
                LocalDate.of(2026, 10, 1),   // доходов в фикстуре нет → 1-е
                LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 12, 1));
        assertThat(out).extracting(EventSnapshot::plannedAmount)
                .allSatisfy(a -> assertThat(a).isEqualByComparingTo("16000.00"));
    }

    @Test
    @DisplayName("savings n < max: первые n месяцев, к месяцу цели не прижимаются")
    void savings_shortStretch_hugsStart() {
        List<EventSnapshot> out = SandboxLayout.layoutSavings("Горнолыжка",
                new BigDecimal("80000.00"), LocalDate.of(2026, 12, 14), 2, AS_OF, INCOMES,
                SyntheticKind.SAVINGS_CONTRIBUTION);

        assertThat(out).extracting(EventSnapshot::date).containsExactly(
                LocalDate.of(2026, 8, 15), LocalDate.of(2026, 9, 15));
        assertThat(out).extracting(EventSnapshot::plannedAmount)
                .allSatisfy(a -> assertThat(a).isEqualByComparingTo("40000.00"));
    }

    @Test
    @DisplayName("месяц взноса = месяц цели, первый доход позже цели → взнос в день цели")
    void savings_targetMonthIncomeAfterTarget_contributionOnTargetDay() {
        List<EventSnapshot> out = SandboxLayout.layoutSavings("Рюкзак",
                new BigDecimal("8500.00"), LocalDate.of(2026, 8, 10), 1, AS_OF, INCOMES,
                SyntheticKind.SAVINGS_CONTRIBUTION);

        assertThat(out).extracting(EventSnapshot::date)
                .containsExactly(LocalDate.of(2026, 8, 10)); // 15.08 > 10.08 → в сам день цели
        assertThat(out.get(0).plannedAmount()).isEqualByComparingTo("8500.00");
    }

    @Test
    @DisplayName("копейки: последний взнос добирает остаток, сумма сходится точно")
    void savings_pennies_lastContributionAbsorbsRemainder() {
        List<EventSnapshot> out = SandboxLayout.layoutSavings("Тест",
                new BigDecimal("100.00"), LocalDate.of(2026, 10, 31), 3, AS_OF, INCOMES,
                SyntheticKind.SAVINGS_CONTRIBUTION);

        assertThat(out).extracting(EventSnapshot::plannedAmount)
                .containsExactly(new BigDecimal("33.33"), new BigDecimal("33.33"), new BigDecimal("33.34"));
        assertThat(out.stream().map(EventSnapshot::plannedAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("синтетика проходит фильтры движка: PLAN/PLANNED/без факта/без wishlist")
    void synthetic_passesEngineFilters() {
        List<EventSnapshot> out = SandboxLayout.layoutSavings("Копилка",
                new BigDecimal("1000.00"), LocalDate.of(2026, 9, 30), 2, AS_OF, INCOMES,
                SyntheticKind.SAVINGS_CONTRIBUTION);

        assertThat(out).allSatisfy(e -> {
            assertThat(e.eventKind()).isEqualTo(EventKind.PLAN);
            assertThat(e.status()).isEqualTo(EventStatus.PLANNED);
            assertThat(e.type()).isEqualTo(EventType.EXPENSE);
            assertThat(e.factAmount()).isNull();
            assertThat(e.wishlistStatus()).isNull();
            assertThat(e.id()).isNull();
            assertThat(e.description()).isEqualTo("Копилка");
            assertThat(e.syntheticKind()).isEqualTo(SyntheticKind.SAVINGS_CONTRIBUTION);
        });
    }

    // ── layoutOneOff ────────────────────────────────────────────────────────

    @Test
    @DisplayName("разовая: один расход в дату, TRY_ON")
    void oneOff_singleExpenseAtDate() {
        List<EventSnapshot> out = SandboxLayout.layoutOneOff("Велокресло",
                new BigDecimal("2500.00"), LocalDate.of(2026, 8, 20));

        assertThat(out).hasSize(1);
        assertThat(out.get(0).date()).isEqualTo(LocalDate.of(2026, 8, 20));
        assertThat(out.get(0).plannedAmount()).isEqualByComparingTo("2500.00");
        assertThat(out.get(0).syntheticKind()).isEqualTo(SyntheticKind.TRY_ON);
    }

    // ── кредит ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("monthlyPmt совпадает с формулой WishlistSimulationService.computeCreditDelta")
    void monthlyPmt_matchesExistingCreditFormula() {
        BigDecimal amount = new BigDecimal("1300000.00");
        BigDecimal rate = new BigDecimal("18.0");
        int term = 60;

        BigDecimal expected = WishlistSimulationService.computeCreditDelta(
                amount, LocalDate.of(2026, 9, 1), YearMonth.of(2026, 7), term + 2, rate, term)
                .monthlyPMT();
        assertThat(SandboxLayout.monthlyPmt(amount, rate, term)).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("нулевая ставка: PMT = сумма/срок")
    void monthlyPmt_zeroRate() {
        assertThat(SandboxLayout.monthlyPmt(new BigDecimal("1200.00"), BigDecimal.ZERO, 12))
                .isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("исчезающе малая ставка — почти сумма на срок, а не деление на ноль")
    void monthlyPmt_vanishingRate() {
        assertThat(SandboxLayout.monthlyPmt(new BigDecimal("1200.00"), new BigDecimal("1E-40"), 12))
                .isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("срок сверх точной дроби — DECIMAL128 и быстро: платёж — почти одни проценты, P·r = 12,3456 → 12,35")
    void monthlyPmt_hugeTermFallsBackToDecimal128() {
        // Точной дробью 1212^10 000 000 — сто миллионов бит: поток занят на минуты (примерка и «Что с капиталом» срок не ограничивают).
        BigDecimal pmt = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                SandboxLayout.monthlyPmt(new BigDecimal("1234.56"), new BigDecimal("12"), 10_000_000));
        assertThat(pmt).isEqualByComparingTo("12.35");
    }

    @Test
    @DisplayName("ставка 0 и исчезающе малая на огромном сроке — сумма на срок, а не деление на ноль (ревью Codex на #304)")
    void monthlyPmt_zeroAndVanishingRateHugeTerm() {
        assertThat(SandboxLayout.monthlyPmt(new BigDecimal("100000"), BigDecimal.ZERO, 100_000))
                .isEqualByComparingTo("1.00");
        assertThat(SandboxLayout.monthlyPmt(new BigDecimal("100000"), new BigDecimal("1E-40"), 100_000))
                .isEqualByComparingTo("1.00");
    }

    @Test
    @DisplayName("ставка с экспонентой (1E+1 — масштаб −1) — как 10")
    void monthlyPmt_rateWithExponent() {
        assertThat(SandboxLayout.monthlyPmt(new BigDecimal("120000"), new BigDecimal("1E+1"), 12))
                .isEqualByComparingTo(SandboxLayout.monthlyPmt(new BigDecimal("120000"), new BigDecimal("10"), 12));
    }

    @Test
    @DisplayName("кредит: PMT-серия с месяца после покупки, в день числа покупки")
    void credit_pmtSeriesFromMonthAfterPurchase() {
        List<EventSnapshot> out = SandboxLayout.layoutCredit("Машина",
                new BigDecimal("300000.00"), LocalDate.of(2026, 9, 30), new BigDecimal("12.0"), 3);

        BigDecimal pmt = SandboxLayout.monthlyPmt(new BigDecimal("300000.00"), new BigDecimal("12.0"), 3);
        assertThat(out).extracting(EventSnapshot::date).containsExactly(
                LocalDate.of(2026, 10, 30), LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 30));
        assertThat(out).extracting(EventSnapshot::plannedAmount)
                .allSatisfy(a -> assertThat(a).isEqualByComparingTo(pmt));
        assertThat(out).allSatisfy(e ->
                assertThat(e.syntheticKind()).isEqualTo(SyntheticKind.TRY_ON));
    }

    @Test
    @DisplayName("кредит: кламп day-of-month по длине месяца (31 → 30.09, 31.10, 30.11)")
    void credit_dayOfMonthClamped() {
        List<EventSnapshot> out = SandboxLayout.layoutCredit("Машина",
                new BigDecimal("300000.00"), LocalDate.of(2026, 8, 31), new BigDecimal("12.0"), 3);

        assertThat(out).extracting(EventSnapshot::date).containsExactly(
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 10, 31),
                LocalDate.of(2026, 11, 30));
    }

    // ── goalContributions (срез 6, п. 1, решение 79) ───────────────────────

    private static final List<LocalDate> SALARY_25 = List.of(
            LocalDate.of(2026, 11, 25), LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 25));

    @Test
    @DisplayName("взносы цели: 64 000 к 1 июля при зарплате 25-го — по 8 000, 8 взносов до 25 июня")
    void goal_specExample() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("64000.00"), LocalDate.of(2027, 7, 1), LocalDate.of(2026, 11, 18), SALARY_25);

        assertThat(c.monthly()).isEqualByComparingTo("8000.00");
        assertThat(c.lastAmount()).isEqualByComparingTo("8000.00");
        assertThat(c.day()).isEqualTo(25);
        assertThat(c.onIncomeDay()).isTrue();
        assertThat(c.count()).isEqualTo(8);
        assertThat(c.first()).isEqualTo(LocalDate.of(2026, 11, 25));
        assertThat(c.last()).isEqualTo(LocalDate.of(2027, 6, 25));
    }

    @Test
    @DisplayName("взносы цели: копейки остатка — у последнего, сумма взносов равна остатку")
    void goal_kopecksGoToLast() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("10000.00"), LocalDate.of(2027, 1, 31), LocalDate.of(2026, 11, 18), SALARY_25);

        assertThat(c.count()).isEqualTo(3);
        assertThat(c.monthly()).isEqualByComparingTo("3333.33");
        assertThat(c.lastAmount()).isEqualByComparingTo("3333.34");
        assertThat(c.monthly().multiply(BigDecimal.valueOf(c.count() - 1)).add(c.lastAmount()))
                .isEqualByComparingTo("10000.00");
    }

    @Test
    @DisplayName("взносы цели: доход в день срока — взнос в этот день входит")
    void goal_incomeOnTargetDayCounts() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("3000.00"), LocalDate.of(2027, 1, 25), LocalDate.of(2026, 11, 18), SALARY_25);

        assertThat(c.count()).isEqualTo(3);
        assertThat(c.last()).isEqualTo(LocalDate.of(2027, 1, 25));
    }

    @Test
    @DisplayName("взносы цели: доход раньше начала не берётся — день следующего дохода, с него и первый взнос")
    void goal_incomeBeforeFromSkipped() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("2000.00"), LocalDate.of(2027, 1, 31), LocalDate.of(2026, 11, 26),
                List.of(LocalDate.of(2026, 11, 25), LocalDate.of(2026, 12, 10)));

        assertThat(c.day()).isEqualTo(10);
        assertThat(c.first()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(c.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("взносы цели: два дохода в месяц — день первого дохода месяца, как у шага 2а; "
            + "с какого дня ни считать — тот же")
    void goal_twoIncomes_firstOfMonthAndStable() {
        List<LocalDate> incomes = List.of(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 28),
                LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 28), LocalDate.of(2027, 2, 15));

        SandboxLayout.GoalContributions fromStart = SandboxLayout.goalContributions(
                new BigDecimal("3000.00"), LocalDate.of(2027, 2, 20), LocalDate.of(2026, 12, 2), incomes);
        SandboxLayout.GoalContributions afterFirst = SandboxLayout.goalContributions(
                new BigDecimal("2000.00"), LocalDate.of(2027, 2, 20), LocalDate.of(2026, 12, 16), incomes);

        assertThat(fromStart.day()).isEqualTo(15);
        assertThat(fromStart.first()).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(afterFirst.day()).as("не 28-е: следующий доход после начала — не день взноса").isEqualTo(15);
        assertThat(afterFirst.first()).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(afterFirst.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("взносы цели: срок в этом месяце, дохода следующего нет — день ближайшего дохода не раньше начала")
    void goal_noIncomeNextMonth_nearestFromStart() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("2000.00"), LocalDate.of(2026, 12, 31), LocalDate.of(2026, 12, 2),
                List.of(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 20)));

        assertThat(c.day()).isEqualTo(20);
        assertThat(c.first()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(c.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("ревью #270: крошечный остаток на много месяцев — ни отрицательного, ни нулевого взноса; сумма — остаток")
    void goal_tinyRemainder_noNegativeOrZero() {
        // 10,00 на 60 взносов: HALF_UP дал бы 0,17 × 59 = 10,03 и последний −0,03.
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("10.00"), LocalDate.of(2031, 12, 31), LocalDate.of(2026, 12, 2), List.of());
        assertThat(c.count()).isEqualTo(60);
        assertThat(c.monthly()).isEqualByComparingTo("0.16");
        assertThat(c.lastAmount()).isEqualByComparingTo("0.56");

        // 0,20 на 60: копеек меньше, чем взносов, — взносов по копейке.
        SandboxLayout.GoalContributions k = SandboxLayout.goalContributions(
                new BigDecimal("0.20"), LocalDate.of(2031, 12, 31), LocalDate.of(2026, 12, 2), List.of());
        assertThat(k.count()).isEqualTo(20);
        assertThat(k.monthly()).isEqualByComparingTo("0.01");
        assertThat(k.lastAmount()).isEqualByComparingTo("0.01");
        assertThat(k.last()).isEqualTo(LocalDate.of(2028, 8, 1));

        // Меньше копейки — копить нечего, а не деление на ноль (ревью #270, второй круг).
        assertThat(SandboxLayout.goalContributions(
                new BigDecimal("0.004"), LocalDate.of(2031, 12, 31), LocalDate.of(2026, 12, 2), List.of()).count())
                .isZero();
    }

    @Test
    @DisplayName("взносы цели: дохода в плане нет — 1-го числа, не «в день зарплаты»")
    void goal_noIncome_firstOfMonth() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("6000.00"), LocalDate.of(2027, 3, 15), LocalDate.of(2026, 11, 18), List.of());

        assertThat(c.day()).isEqualTo(1);
        assertThat(c.onIncomeDay()).isFalse();
        assertThat(c.first()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(c.last()).isEqualTo(LocalDate.of(2027, 3, 1));
        assertThat(c.count()).isEqualTo(4);
        assertThat(c.monthly()).isEqualByComparingTo("1500.00");
    }

    @Test
    @DisplayName("взносы цели: 31-го в коротком месяце — последним днём месяца, как у повтора")
    void goal_dayClampedToMonthLength() {
        SandboxLayout.GoalContributions c = SandboxLayout.goalContributions(
                new BigDecimal("3000.00"), LocalDate.of(2027, 2, 28), LocalDate.of(2026, 12, 1),
                List.of(LocalDate.of(2026, 12, 31)));

        assertThat(c.day()).isEqualTo(31);
        assertThat(c.count()).isEqualTo(3);
        assertThat(c.last()).isEqualTo(LocalDate.of(2027, 2, 28));
    }

    @Test
    @DisplayName("взносы цели: до срока ни одного дня взноса или копить нечего — взносов нет")
    void goal_nothingToSchedule() {
        assertThat(SandboxLayout.goalContributions(new BigDecimal("5000.00"), LocalDate.of(2026, 11, 24),
                LocalDate.of(2026, 11, 18), SALARY_25).count()).isZero();
        assertThat(SandboxLayout.goalContributions(BigDecimal.ZERO, LocalDate.of(2027, 7, 1),
                LocalDate.of(2026, 11, 18), SALARY_25).count()).isZero();
        assertThat(SandboxLayout.goalContributions(new BigDecimal("-1.00"), LocalDate.of(2027, 7, 1),
                LocalDate.of(2026, 11, 18), SALARY_25).count()).isZero();
    }
}
