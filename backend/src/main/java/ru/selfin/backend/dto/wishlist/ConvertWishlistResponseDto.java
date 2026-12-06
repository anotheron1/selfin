package ru.selfin.backend.dto.wishlist;

import java.util.UUID;

/**
 * Ответ «Решить» ({@code POST /wishlist/items/{id}/fix}): новый статус источника + ссылка на созданную копилку.
 * Имя — от снятой ручки конверсии.
 *
 * @param wishlistItemId  id исходного item'а
 * @param newStatus       новый статус источника (всегда FIXED)
 * @param convertedTo     {kind, id} копилки, созданной из хотелки-события (FUND), иначе null
 * @param artifactKind    EVENT_PARAMS | FUND | FUND_WITH_CREDIT | FUND_PARAMS
 * @param recurringRuleId id правила графика кредита, если он поставлен, иначе null
 */
public record ConvertWishlistResponseDto(
        UUID wishlistItemId,
        String newStatus,
        WishlistItemDto.ConvertedToDto convertedTo,
        String artifactKind,
        UUID recurringRuleId
) {}
