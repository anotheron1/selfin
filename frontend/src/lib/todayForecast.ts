import type { PocketResponse } from '../types/api';
import { fmtDayShort, fmtRub } from './format';
import { pocketState } from './gapMode';

/**
 * Сводка выбранного срока для «Сегодня» и пояснение дат в «Из чего число».
 *
 * Движок `PocketEngine` складывает «Ещё уйдёт» и «Придёт» до дня самого низкого остатка
 * (`minPoint.date`), а остаток на конец срока берётся строго из точки `horizon.endDate`
 * (информационный хвост траектории §3.9 в него не попадает).
 */

export interface HorizonSummary {
    /**
     * Подписанный срок, когда его ещё не назвала верхняя строка шапки (режим нехватки/НЗ)
     * или при fallback (готовый `horizon.label`). В обычном режиме без fallback — `null`,
     * чтобы не повторять дату срока из «Свободно до …».
     */
    horizonNote: string | null;
    /** Баланс по плану на `horizon.endDate`; null, если в траектории нет точки этой даты. */
    endBalance: { label: string; amount: string } | null;
}

export interface BreakdownDates {
    /** Подпись выбранного срока при нехватке/НЗ или fallback; в обычном состоянии срок уже назван в шапке. */
    horizonLine: string | null;
    /** День наименьшего остатка в пределах выбранного срока. */
    minLine: string;
    /** Короткое пояснение, что строки ниже посчитаны до этого дня (и дальше по плану не ниже). */
    note: string;
}

function horizonText(horizon: PocketResponse['horizon']): string {
    const label = horizon.label.trim();
    return label || `до ${fmtDayShort(horizon.endDate)}`;
}

/**
 * Баланс на конец выбранного срока — строго из точки `horizon.endDate`.
 * Последнюю точку траектории брать нельзя: короткий горизонт несёт за собой информационный хвост (§3.9).
 */
export function horizonEndBalance(p: PocketResponse): number | null {
    const point = p.trajectory.find(pt => pt.date === p.horizon.endDate);
    return point ? point.balance : null;
}

/** Подписанный срок (без повтора в шапке) и «По плану на …» рядом с прогнозом на «Сегодня». */
export function buildHorizonSummary(p: PocketResponse): HorizonSummary {
    const shortDate = fmtDayShort(p.horizon.endDate);
    const balance = horizonEndBalance(p);
    const showHorizonNote = pocketState(p) !== 'ok' || p.horizon.fallback;
    return {
        horizonNote: showHorizonNote ? `Срок — ${horizonText(p.horizon)}` : null,
        endBalance: balance == null ? null : { label: `По плану на ${shortDate}`, amount: fmtRub(balance) },
    };
}

/**
 * Пояснение дат для раскрытого «Из чего число»: день наименьшего остатка и короткая фраза,
 * что расходы и доходы ниже относятся к этому дню (в обычном состоянии срок уже назван в шапке).
 */
export function buildBreakdownDates(p: PocketResponse): BreakdownDates {
    const minShort = fmtDayShort(p.minPoint.date);
    const today = p.trajectory[0]?.date ?? null;
    const isToday = today != null && p.minPoint.date === today;
    const sameAsEnd = p.minPoint.date === p.horizon.endDate;
    const showHorizon = pocketState(p) !== 'ok' || p.horizon.fallback;

    const horizonLine = showHorizon ? `Срок — ${horizonText(p.horizon)}` : null;
    const minLine = `Самый низкий остаток — ${isToday ? `сегодня, ${minShort}` : minShort}`;
    const base = isToday ? 'Расходы и доходы ниже — на сегодня' : 'Расходы и доходы ниже — до этого дня';
    const note = sameAsEnd ? `${base}.` : `${base}; дальше по плану не ниже.`;

    return { horizonLine, minLine, note };
}

