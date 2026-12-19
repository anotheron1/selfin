package ru.selfin.backend.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.SortedMap;

/**
 * Долг с привязанным платежом — ипотека, кредит (разбор {@code s6-mortgage-capital}, вариант В): тает на тело каждого
 * платежа. В месяце проценты начисляются один раз — на остаток до платежей месяца, по ставке ⁄ 12; остальное — тело.
 *
 * <p>Около, а не график банка (запрет 3): банк считает проценты по дням, месяц без платежа проценты не копит. Число
 * банка главнее — «Переоценить» начинает отсчёт от него заново.
 */
final class DebtPaydown {

    /** Годовая ставка в процентах ⁄ 1200 — ставка месяца. */
    static final BigDecimal MONTHS_PERCENT = BigDecimal.valueOf(1200);

    private DebtPaydown() {}

    /**
     * Остаток долга после платежей по месяцам. Платёж не больше процентов долг не двигает; ниже нуля долг не уходит.
     *
     * @param balance оценка долга, от которой считать
     * @param ratePct годовая ставка, %; 0 — весь платёж в тело
     * @param paid    платежи после оценки, суммой за месяц, по порядку месяцев
     */
    static BigDecimal remaining(BigDecimal balance, BigDecimal ratePct, SortedMap<YearMonth, BigDecimal> paid) {
        BigDecimal left = balance;
        for (BigDecimal pay : paid.values()) {
            BigDecimal principal = pay.subtract(monthlyInterest(left, ratePct));
            if (principal.signum() > 0) left = left.subtract(principal).max(BigDecimal.ZERO);
        }
        return left;
    }

    /**
     * Проценты месяца на остаток: ставка ⁄ 12, до копеек по правилам математики. Одна формула для долга и для графика
     * кредита ({@link WishlistSimulationService#computeCreditDelta}) — так же считает кредитный калькулятор банка.
     */
    static BigDecimal monthlyInterest(BigDecimal left, BigDecimal ratePct) {
        return left.multiply(ratePct).divide(MONTHS_PERCENT, 2, RoundingMode.HALF_UP);
    }
}
