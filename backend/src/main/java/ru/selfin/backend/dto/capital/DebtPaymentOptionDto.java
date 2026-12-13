package ru.selfin.backend.dto.capital;

import java.math.BigDecimal;
import java.util.UUID;

/** Бронь с повтором, которой можно гасить долг: имя — как в журнале, сумма платежа. */
public record DebtPaymentOptionDto(UUID ruleId, String name, BigDecimal amount) {}
