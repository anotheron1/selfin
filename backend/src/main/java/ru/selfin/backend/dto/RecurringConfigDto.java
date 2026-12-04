package ru.selfin.backend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import ru.selfin.backend.model.enums.RecurringFrequency;

import java.time.LocalDate;

/**
 * Под-DTO для recurring-блока в FinancialEventCreateDto / EventUpdateDto.
 * Поле {@code startDate} трактуется как read-only после создания (см. spec, I8).
 */
public record RecurringConfigDto(
        @NotNull RecurringFrequency frequency,
        @Min(1) @Max(31) Integer dayOfMonth,    // обязателен для MONTHLY/YEARLY; для WEEKLY допускается null (берётся число даты)
        @Min(1) @Max(12) Integer monthOfYear,   // только для YEARLY
        LocalDate startDate,                    // на edit игнорируется/отвергается
        LocalDate endDate,                      // null = бессрочно
        @Min(1) @Max(7) Integer dayOfWeek       // только для WEEKLY (ISO 1=Пн..7=Вс); на create можно опустить (берётся из startDate)
) {
    /** Обратная совместимость для MONTHLY/YEARLY вызовов без dayOfWeek. */
    public RecurringConfigDto(RecurringFrequency frequency, Integer dayOfMonth, Integer monthOfYear,
                              LocalDate startDate, LocalDate endDate) {
        this(frequency, dayOfMonth, monthOfYear, startDate, endDate, null);
    }
}
