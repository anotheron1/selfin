package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.selfin.backend.dto.wishlist.MonthDeltaDto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Эталоны аннуитета: платёж {@link SandboxLayout#monthlyPmt} и долг по месяцам
 * {@link WishlistSimulationService#computeCreditDelta}.
 *
 * <p>Почему числа верны: три кредита сверены 18.12.2026 с кредитным калькулятором Сравни.ру — платёж, сумма
 * процентов за срок и остаток долга перед последним платежом совпали до копейки. Модель у калькулятора та же, что
 * здесь: проценты месяца — остаток × ставка ⁄ 1200, до копеек по правилам математики. Четвёртый — кредит на месяц:
 * 3 491 108 × 1,02625 = 3 582 749,585 ровно, до копеек — 3 582 749,59; калькулятор, как и прежний расчёт в
 * {@code double}, даёт ,58 — двоичная дробь чуть меньше половины. Ещё две ровные полукопейки — точной дробью (ревью
 * Codex на #304): 3 003 × 1298 ⁄ 1200 = 3 248,245 → ,25; 723 × 121² ⁄ (120 × 241) = 366,025 → ,03 — у них ставка месяца
 * 98 ⁄ 1200 и 10 ⁄ 1200 бесконечной десятичной дробью, и округлённая ставка уводила платёж вниз. Ставка 0 — сумма на
 * срок: 100 000 ⁄ 7 = 14 285,71.
 * Решения о точности, округлении и последнем платеже — {@code docs/superpowers/specs/2026-12-18-annuity-bigdecimal-design.md}.
 */
class AnnuityRegressionTest {

    /** Покупка в январе 2027 при текущем декабре 2026 — месяц 0; горизонт шире любого срока. */
    private static final YearMonth NOW = YearMonth.of(2026, 12);
    private static final LocalDate PURCHASE = LocalDate.of(2027, 1, 18);
    private static final int HORIZON = 400;

    @ParameterizedTest(name = "{0} под {1} % на {2} мес. — {3}")
    @CsvSource({
            "120000,     19.9,  12,  11110.40",
            "1200000,    21.9,  360, 21932.62",
            "1000000,    12,    60,  22244.45",
            "3491108.00, 31.50, 1,   3582749.59",
            "3003,       98,    1,   3248.25",
            "723,        10,    2,   366.03",
            "100000,     0,     7,   14285.71",
    })
    @DisplayName("платёж — как у калькулятора банка; на ровной половине копейки — вверх, без ошибки double и дроби ставки")
    void monthlyPmt(BigDecimal amount, BigDecimal rate, int term, BigDecimal expected) {
        assertThat(SandboxLayout.monthlyPmt(amount, rate, term)).isEqualByComparingTo(expected);
    }

    @ParameterizedTest(name = "{0} под {1} % на {2} мес.: перед последним — {3}")
    @CsvSource({
            "120000,  19.9, 12,  10929.14",
            "1200000, 21.9, 360, 21574.90",
            "1000000, 12,   60,  22024.01",
            "100000,  0,    7,   14285.74",
    })
    @DisplayName("долг перед последним платежом — как у калькулятора банка; последний месяц гасит его в ноль, платёж — равный")
    void debtClosesToZero(BigDecimal amount, BigDecimal rate, int term, BigDecimal beforeLast) {
        List<MonthDeltaDto> delta = credit(amount, rate, term);
        BigDecimal pmt = SandboxLayout.monthlyPmt(amount, rate, term);

        assertThat(delta).hasSize(term + 1);
        BigDecimal debt = BigDecimal.ZERO;
        for (MonthDeltaDto d : delta.subList(0, term)) debt = debt.add(d.liabilityDelta());
        assertThat(debt).as("долг после предпоследнего платежа").isEqualByComparingTo(beforeLast);
        assertThat(debt.add(delta.get(term).liabilityDelta())).as("долг после последнего").isZero();
        // Вариант Б спеки (3.4): платежи со счёта равные до конца, как в графике, — хвост остаётся в теле последнего.
        assertThat(delta.subList(1, term + 1)).extracting(MonthDeltaDto::accountDelta)
                .allSatisfy(a -> assertThat(a).isEqualByComparingTo(pmt.negate()));
    }

    @Test
    @DisplayName("120 000 под 19,9 %: тело первых платежей — как у калькулятора, капитал растёт на тело")
    void principalByMonth() {
        List<MonthDeltaDto> delta = credit(new BigDecimal("120000"), new BigDecimal("19.9"), 12);

        assertThat(delta.get(0).liabilityDelta()).isEqualByComparingTo("120000");
        assertThat(delta.subList(1, 3)).extracting(MonthDeltaDto::liabilityDelta)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("-9120.40"), new BigDecimal("-9271.65"));
        assertThat(delta.subList(1, 3)).allSatisfy(d ->
                assertThat(d.capitalDelta()).isEqualByComparingTo(d.liabilityDelta().negate()));
    }

    private static List<MonthDeltaDto> credit(BigDecimal amount, BigDecimal rate, int term) {
        return WishlistSimulationService.computeCreditDelta(amount, PURCHASE, NOW, HORIZON, rate, term).delta();
    }
}
