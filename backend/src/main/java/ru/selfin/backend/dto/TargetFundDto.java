package ru.selfin.backend.dto;

import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.FundStatus;
import ru.selfin.backend.model.enums.WishlistStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

public record TargetFundDto(
        UUID id,
        String name,
        BigDecimal targetAmount,
        /**
         * Сколько уже накоплено. У копилки с {@code accountId} это остаток СЧЁТА, а не
         * сохранённое поле копилки: два числа за одни деньги неизбежно разъедутся (§3.3).
         */
        BigDecimal currentBalance,
        /** Счёт, на котором лежат деньги цели; {@code null} — виртуальный конверт (§3.3). */
        UUID accountId,
        FundStatus status,
        Integer priority,
        /** Желаемая дата достижения цели, заданная пользователем */
        LocalDate targetDate,
        /**
         * Когда цель наберётся в нынешнем темпе — «В нынешнем темпе — к &lt;месяцу&gt;» (Р9-Б, ANO-219);
         * {@code null} — темпа ещё нет. Не второй срок: срок — {@code targetDate}.
         */
        LocalDate estimatedCompletionDate,
        FundPurchaseType purchaseType,
        BigDecimal creditRate,
        Integer creditTermMonths,
        /**
         * Статус хотелки; {@code null} — копилка не из «Хотелок». OPEN и DISMISSED — вне плана:
         * ядро их взносы не держит, «Цели» ставят такую копилку в конец с пометкой (Р8, ANO-218).
         */
        WishlistStatus wishlistStatus,
        /** НЗ (срез 4, п. 7): первым в «Целях», не удаляется; без счёта переводов не принимает. */
        boolean reserve,
        /** Точный факт последнего перевода; заполнен только ответом POST /funds/{id}/transfer. */
        UUID transferEventId) {
}
