import type { Account, TargetFund } from '../types/api';
import { fmtNum, fmtRub } from './format';

/**
 * Правила компактного выбора копилки в форме «+» (вариант А: одна строка «В копилку · [название]» с раскрываемой
 * плашкой на 390 и 1440 px). Чистые функции — вид в `components/FundPicker.tsx`.
 */

/**
 * Автовыбор единственной доступной копилки: когда копилка одна и ещё ничего не выбрано, она подставляется сама;
 * при нескольких — выбор остаётся за человеком.
 */
export function autoFundId(choices: Pick<TargetFund, 'id'>[], current: string | undefined): string | undefined {
    if (current != null || choices.length !== 1) return current;
    return choices[0].id;
}

/**
 * Текст в строке выбора копилки: «Загрузка…», имя выбранной, «Выбери копилку» при нескольких без выбора,
 * «Нет доступных копилок» при пустом списке.
 */
export function fundTriggerText(p: {
    loaded: boolean;
    choices: Pick<TargetFund, 'id' | 'name'>[];
    selected: Pick<TargetFund, 'id' | 'name'> | undefined;
}): { text: string; placeholder: boolean } {
    if (!p.loaded) return { text: 'Загрузка…', placeholder: true };
    if (p.selected) return { text: p.selected.name, placeholder: false };
    if (p.choices.length === 0) return { text: 'Нет доступных копилок', placeholder: true };
    return { text: 'Выбери копилку', placeholder: true };
}

/** Раскрывать список есть смысл, когда данные загружены и есть больше одного варианта (или выбор ещё не сделан). */
export const fundCanExpand = (loaded: boolean, choices: readonly unknown[], selected: unknown): boolean =>
    loaded && choices.length > 0 && (choices.length > 1 || selected == null);

/**
 * Короткая подпись копилки в раскрытом списке, чтобы различать похожие копилки: счёт (если есть) и прогресс
 * по надёжным полям `TargetFund`. Пустая строка, если кроме имени показать нечего.
 */
export function fundOptionMeta(
    fund: Pick<TargetFund, 'accountId' | 'currentBalance' | 'targetAmount'>,
    accounts: Pick<Account, 'id' | 'name'>[],
): string {
    const account = fund.accountId ? accounts.find(a => a.id === fund.accountId) : undefined;
    const progress = fund.targetAmount != null && fund.targetAmount > 0
        ? `${fmtNum(fund.currentBalance)} из ${fmtRub(fund.targetAmount)}`
        : fund.currentBalance > 0
            ? fmtRub(fund.currentBalance)
            : null;
    return [account?.name, progress].filter(Boolean).join(' · ');
}

