package ru.selfin.backend.dto;

import java.util.UUID;

/**
 * К какой брони относится запись (П3 спринта 9, решение 83): привязка из карточки, отвязка и перепривязка.
 *
 * @param planId бронь; {@code null} — без брони
 */
public record FactBookingDto(UUID planId) {
}
