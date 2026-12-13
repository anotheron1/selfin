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

/**
 * `/wishlist/simulation` отдаёт цель или кредит, созданные из хотелки, ещё и своей строкой. На «Примерить покупку»
 * решение — одна строка, у хотелки (вид — из созданного, `decidedLine`); созданное живёт на «Целях».
 */
export function withoutMade<T extends Pick<WishlistItem, 'id' | 'convertedTo'>>(wishes: T[]): T[] {
    const made = new Set(wishes.map(w => w.convertedTo?.id));
    return wishes.filter(w => !made.has(w.id));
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
 * @param purchaseType вид созданной цели: «Частями» — вопрос про покупку частями (решение 72), не про копилку; то же
 *   имя, что у отказа под вопросом (`dismissFailure`)
 * @returns строки диалога или `null` — созданного нет, «Отложить» пишет статус сразу
 */
export function dismissQuestion(item: Pick<WishlistItem, 'convertedTo'>, purchaseType?: string | null): DismissQuestion | null {
    if (!item.convertedTo) return null;
    if (item.convertedTo.kind === 'EVENT') return { stays: 'Созданный план останется в расчёте.', also: 'Удалить и созданный план' };
    return purchaseType === 'CREDIT'
        ? { stays: 'Созданная покупка частями и её платежи останутся в расчёте.', also: 'Удалить и созданную покупку частями' }
        : { stays: 'Созданная копилка останется в расчёте.', also: 'Удалить и созданную копилку' };
}
