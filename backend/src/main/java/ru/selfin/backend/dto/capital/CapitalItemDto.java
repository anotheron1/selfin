package ru.selfin.backend.dto.capital;

import ru.selfin.backend.model.enums.CapitalItemKind;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Статья капитала.
 *
 * @param currentValue  стоимость: последняя оценка; у долга со ставкой и привязанной бронью — оценка минус тело
 *                      платежей после неё (V45)
 * @param lastValuedAt  дата последней оценки
 * @param isArchived    последняя оценка — ноль («Продал», «Погасил»)
 * @param rate          годовая ставка долга, %; null — не задана
 * @param paymentRuleId бронь с повтором, которая гасит долг; null — не привязана
 */
public record CapitalItemDto(
        UUID id,
        CapitalItemKind kind,
        String name,
        String description,
        Instant createdAt,
        BigDecimal currentValue,
        LocalDate lastValuedAt,
        boolean isArchived,
        BigDecimal rate,
        UUID paymentRuleId
) {}
