package ru.selfin.backend.dto.capital;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Чем гасится долг (V45): бронь с повтором и годовая ставка. Ставится целиком: null снимает.
 *
 * @param ruleId бронь с повтором — расход; null — отвязать
 * @param rate   годовая ставка, %, до двух знаков после запятой — как в базе; 0 — весь платёж в тело; null — не задана
 */
public record DebtPaymentDto(
        UUID ruleId,
        @DecimalMin("0") @DecimalMax("99.99") @Digits(integer = 2, fraction = 2) BigDecimal rate
) {}
