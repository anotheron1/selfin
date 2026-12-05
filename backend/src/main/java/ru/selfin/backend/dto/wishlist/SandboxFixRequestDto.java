package ru.selfin.backend.dto.wishlist;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Параметры примерки, которые «Зафиксировать» переносит в реальный план (ANO-34 §1).
 *
 * <p>До этого фиксация меняла только статус, а подкрученные в окне примерки сумма/дата/растяжка
 * жили в клиентском черновике и терялись: пользователь видел одно, а план получал другое.
 *
 * @param sourceKind       WISHLIST (событие) | SAVINGS | CREDIT (фонд)
 * @param amount           сумма из примерки. ВНИМАНИЕ: у фонда это ОСТАТОК (сколько ещё
 *                         докопить), а не полная цель — см. {@code PocketSandboxService.buildItems}
 * @param date             дата из примерки; обязательна при {@code stretchMonths} 0/null,
 *                         иначе выводится из растяжки
 * @param stretchMonths    растяжка ползунком; ≥ 1 задаёт дату цели и побеждает поле даты
 * @param creditRate       ставка, % годовых: 0 — рассрочка (срез 6, п. 4); у «частями» обязательна,
 *                         без способа — только CREDIT, null — не менять
 * @param creditTermMonths срок, мес.: у «частями» обязателен, без способа — только CREDIT, null — не менять
 * @param method           способ «Решить» (срез 6, п. 4); {@code null} — как до среза: вид решает растяжка
 *                         у хотелки и тип у фонда. Старый интерфейс зовёт ручку без способа до PR 5
 */
public record SandboxFixRequestDto(
        @NotBlank String sourceKind,
        @NotNull @Positive BigDecimal amount,
        LocalDate date,
        @PositiveOrZero Integer stretchMonths,
        @DecimalMin("0") @DecimalMax("99.99") BigDecimal creditRate,
        @Min(1) @Max(360) Integer creditTermMonths,
        Method method
) {
    /** Способ «Решить»: разом — трата на дату, копить — цель с взносами, частями — график платежей бронью. */
    public enum Method { ONCE, SAVE, PARTS }

    /** Растяжка как число: null трактуется как «без растяжки». */
    public int stretchOrZero() {
        return stretchMonths != null ? stretchMonths : 0;
    }
}
