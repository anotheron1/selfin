package ru.selfin.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import ru.selfin.backend.model.enums.FundPurchaseType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * @param targetAmount цель; {@code null} или 0 — копилка без цели (ANO-199). Поле формы подписано
 *                     «необязательно» с 16.03, вместе со спекой планировщика, где такая копилка
 *                     описана явно, — а сервер требовал цель с 08.03. Ноль — не отказ: его вводят
 *                     как раз те, кто хотел копилку без цели (правило 5).
 * @param accountId счёт, на котором физически лежат деньги цели (спека §3.3). {@code null} —
 *                  виртуальный конверт, как раньше: пополняется переводом и держит собственный
 *                  остаток. Если задан, {@code currentBalance} перестаёт быть источником правды
 *                  и вычисляется из остатка счёта, а перевод в такую копилку запрещён — деньги
 *                  двигаются на самом счёте. Одна цель на счёт.
 * @param contributions «Ставить взносы в план» (срез 6, пп. 1, 8): {@code true} — взносы по сумме и сроку, без срока
 *                  их нет; {@code false} — взносы вперёд снимаются; {@code null} — как стоят, сменились сумма или
 *                  срок — пересчитываются
 */
public record TargetFundCreateDto(
                @NotBlank String name,
                @PositiveOrZero BigDecimal targetAmount,
                Integer priority,
                LocalDate targetDate,
                FundPurchaseType purchaseType,
                @DecimalMin("0.01") @DecimalMax("99.99") BigDecimal creditRate,
                @Min(1) @Max(360) Integer creditTermMonths,
                UUID accountId,
                Boolean contributions) {

        /** Без «Ставить взносы в план» — как до среза 6. */
        public TargetFundCreateDto(String name, BigDecimal targetAmount, Integer priority,
                                   LocalDate targetDate, FundPurchaseType purchaseType,
                                   BigDecimal creditRate, Integer creditTermMonths, UUID accountId) {
                this(name, targetAmount, priority, targetDate, purchaseType, creditRate,
                        creditTermMonths, accountId, null);
        }

        /** Совместимость с местами, где копилка создаётся виртуальным конвертом. */
        public TargetFundCreateDto(String name, BigDecimal targetAmount, Integer priority,
                                   LocalDate targetDate, FundPurchaseType purchaseType,
                                   BigDecimal creditRate, Integer creditTermMonths) {
                this(name, targetAmount, priority, targetDate, purchaseType, creditRate,
                        creditTermMonths, null);
        }
}
