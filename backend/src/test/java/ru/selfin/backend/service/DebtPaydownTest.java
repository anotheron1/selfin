package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/** Долг с привязанным платежом тает на тело платежа (разбор s6-mortgage-capital, вариант В). */
class DebtPaydownTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);

    private static TreeMap<YearMonth, BigDecimal> paid(long... amounts) {
        TreeMap<YearMonth, BigDecimal> m = new TreeMap<>();
        for (int i = 0; i < amounts.length; i++) m.put(JAN.plusMonths(i), BigDecimal.valueOf(amounts[i]));
        return m;
    }

    @Test
    @DisplayName("6 %: из 29 978 проценты 25 000, тело 4 978; второй месяц — проценты на уменьшенный остаток")
    void principalIsPaymentMinusMonthInterest() {
        BigDecimal rate = new BigDecimal("6");
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(5_000_000), rate, paid(29_978)))
                .isEqualByComparingTo("4995022");
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(5_000_000), rate, paid(29_978, 29_978)))
                .isEqualByComparingTo("4990019.11");
    }

    @Test
    @DisplayName("ставка 0 — весь платёж в тело")
    void zeroRate_wholePaymentIsPrincipal() {
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(100_000), BigDecimal.ZERO, paid(10_000, 10_000)))
                .isEqualByComparingTo("80000");
    }

    @Test
    @DisplayName("платёж меньше процентов долг не двигает, а больше остатка — гасит до нуля")
    void paymentBelowInterestOrAboveBalance() {
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(1_000_000), new BigDecimal("24"), paid(15_000)))
                .as("проценты 20 000 больше платежа").isEqualByComparingTo("1000000");
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(5_000), new BigDecimal("12"), paid(10_000)))
                .isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("без платежей — оценка как есть")
    void noPayments_valueStays() {
        assertThat(DebtPaydown.remaining(BigDecimal.valueOf(700_000), new BigDecimal("10"), new TreeMap<>()))
                .isEqualByComparingTo("700000");
    }
}
