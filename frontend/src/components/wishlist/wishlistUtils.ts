import type { MonthDelta, WishlistItem } from '../../types/api';

/**
 * Что осталось от «Что с капиталом» после среза 6 (п. 18): наложение дельт хотелок на месяцы — им «На годы вперёд» рисует
 * примеренное пунктиром, — заметка после «Отложить» и вопрос у хотелки с созданным.
 */

export interface BaselinePoint { account: number; capital: number; }
export interface ActiveItem { active: boolean; delta: MonthDelta[]; }

/**
 * Накладывает delta всех активных items на baseline. Delta трактуется как поток (flow),
 * применяемый начиная с monthIndex и накапливающийся вперёд.
 */
export function composeTimeline(baseline: BaselinePoint[], items: ActiveItem[]): BaselinePoint[] {
    const accountCum = new Array(baseline.length).fill(0);
    const capitalCum = new Array(baseline.length).fill(0);
    for (const item of items) {
        if (!item.active) continue;
        for (const d of item.delta) {
            for (let i = d.monthIndex; i < baseline.length; i++) {
                accountCum[i] += d.accountDelta;
                capitalCum[i] += d.capitalDelta;
            }
        }
    }
    return baseline.map((p, i) => ({
        account: p.account + accountCum[i],
        capital: p.capital + capitalCum[i],
    }));
}

/**
 * ANO-107: заметка на «Примерить покупку» после «Отложить». Строка из хотелок уходит, а вернуть её можно ниже, в
 * «Отложено», — без заметки путь назад не найти.
 */
export function dismissedNotice(name: string): string {
    return `Отложено: «${name}». Вернуть можно ниже — в «Отложено».`;
}

/** Вопрос перед «Отложить»: что останется в расчёте и как предложить удалить (ANO-210). */
export interface DismissQuestion {
    stays: string;
    also: string;
}

/**
 * Спросить ли перед «Отложить» (ANO-210). У хотелки, из которой создан план или копилка, созданное
 * остаётся в расчёте: отложенная покупка по-прежнему держит деньги, и экран об этом молчал. Спека
 * модуля 29.05: «FIXED → DISMISSED — с подтверждением», «артефакт остаётся или удаляется по явному
 * выбору». Условие — есть созданное: вернувшаяся в обсуждение после конверсии хранит его так же.
 *
 * @returns строки диалога или `null` — созданного нет, «Отложить» пишет статус сразу
 */
export function dismissQuestion(item: Pick<WishlistItem, 'convertedTo'>): DismissQuestion | null {
    if (!item.convertedTo) return null;
    return item.convertedTo.kind === 'EVENT'
        ? { stays: 'Созданный план останется в расчёте.', also: 'Удалить и созданный план' }
        : { stays: 'Созданная копилка останется в расчёте.', also: 'Удалить и созданную копилку' };
}
