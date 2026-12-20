import type { FinancialEvent, PocketResponse, TargetFund } from '../types/api';
import { fmtAmount, fmtDayMonth, fmtDayShort, fmtNum } from './format';
import { pocketState } from './gapMode';
import { ruPlural } from './plural';

/**
 * Слова и порядок «Целей» (срез 6, пп. 6–9; доски S6-G1, S6-G2, S6-G3). Экран сам не считает взносы: строку листа даёт
 * ручка-предпросмотр бэка (`GoalContributions`), строки карточки — плановые переводы цели в журнале.
 */

type WithStatus = Pick<TargetFund, 'wishlistStatus'>;

/**
 * Р8 (ANO-218): цель из «Примерить покупку», которую не решили, — вне плана: её взносы план не держит. На «Целях» она
 * говорит об этом и стоит в конце, но с экрана не уходит — в ней могут быть деньги (Ц15).
 */
export function outOfPlanNote(fund: WithStatus): string | null {
    if (fund.wishlistStatus === 'OPEN') return 'копишь из «Примерить покупку» — пока обсуждается, вне плана';
    if (fund.wishlistStatus === 'DISMISSED') return 'копишь из «Примерить покупку» — отложена, вне плана';
    return null;
}

const MONTH_DATIVE = ['январю', 'февралю', 'марту', 'апрелю', 'маю', 'июню',
    'июлю', 'августу', 'сентябрю', 'октябрю', 'ноябрю', 'декабрю'];

/**
 * Р9 (ANO-219): не второй «Срок», а ответ на «успеваю ли» — когда наберётся при нынешнем темпе. Дата приходит строкой
 * «ГГГГ-ММ-ДД»; читаем её как есть — `new Date` сдвинул бы месяц поясом.
 */
export function paceLine(isoDate: string): string {
    const [year, month] = isoDate.split('-').map(Number);
    return `в нынешнем темпе — к ${MONTH_DATIVE[month - 1]} ${year}`;
}

/** Порядок «Целей» (п. 6): ближний срок выше, без срока — после, вне плана — в конце. Сортировка устойчивая. */
export function goalOrder<T extends WithStatus & Pick<TargetFund, 'targetDate'>>(funds: T[]): T[] {
    const rank = (x: T) => (outOfPlanNote(x) ? 2 : x.targetDate ? 0 : 1);
    return [...funds].sort((a, b) => rank(a) - rank(b)
        || (rank(a) === 0 ? a.targetDate!.localeCompare(b.targetDate!) : 0));
}

/** Взносы, что стоят у цели: ближний незаплаченный перевод серии. */
export interface GoalPlan {
    monthly: number;
    /** День месяца взноса. */
    day: number;
    /** Ближний незаплаченный взнос, ISO. */
    next: string;
    /** В этот день стоит плановый доход: взнос платится из него. */
    onIncomeDay: boolean;
}

/**
 * Взносы цели — плановые переводы в неё с повтором (срез 6, п. 1), незаплаченные, с сегодняшнего дня. Разовый перевод —
 * не взнос. `null` — взносов нет.
 */
export function contributionsOf(events: FinancialEvent[], fundId: string, today: string): GoalPlan | null {
    const next = events
        .filter(e => e.eventKind === 'PLAN' && e.type === 'FUND_TRANSFER' && e.targetFundId === fundId
            && e.status === 'PLANNED' && e.recurringRuleId && e.date != null && e.date >= today)
        .sort((a, b) => a.date!.localeCompare(b.date!))[0];
    if (!next) return null;
    return {
        monthly: Number(next.plannedAmount ?? 0),
        day: next.recurringDayOfMonth ?? Number(next.date!.slice(8)),
        next: next.date!,
        onIncomeDay: events.some(e => e.eventKind === 'PLAN' && e.type === 'INCOME' && e.date === next.date),
    };
}

const hasTarget = (f: Pick<TargetFund, 'targetAmount'>) => f.targetAmount != null && f.targetAmount > 0;

/**
 * Строки карточки цели под полосой (Ц12, Ц14, Ц15): `accent` — взносы акцентом, `note` — мелко серым.
 */
export function planLines(fund: TargetFund, plan: GoalPlan | null): { accent: string | null; note: string | null } {
    if (fund.status === 'REACHED') return { accent: null, note: 'Цель достигнута' };
    const out = outOfPlanNote(fund);
    if (out) return { accent: null, note: out };
    if (plan) {
        return {
            accent: `по ${fmtAmount(plan.monthly)} в месяц, ${plan.day}-го${fund.targetDate ? ` — до ${fmtDayMonth(fund.targetDate)}` : ''}`,
            note: `следующий взнос — ${fmtDayShort(plan.next)}${plan.onIncomeDay ? ', в день зарплаты' : ''}; стоит в плане`,
        };
    }
    // Срок старая карточка писала всегда («Срок: …»): без взносов он здесь, у цели без суммы — один он.
    const parts = [
        fund.targetDate ? `до ${fmtDayMonth(fund.targetDate)}` : null,
        hasTarget(fund) ? 'взносов в плане нет' : null,
        hasTarget(fund) && fund.estimatedCompletionDate ? paceLine(fund.estimatedCompletionDate) : null,
    ].filter(Boolean);
    return { accent: null, note: parts.length ? parts.join(' · ') : null };
}

/**
 * «Поставить взносы» у карточки (п. 2): цель в плане, с суммой, не кредит, взносов нет, не на основной карте — туда бэк
 * переводов не ставит (`GoalContributionService.canSchedule`). Без срока — правка спросит его.
 */
export const canContribute = (fund: TargetFund, plan: GoalPlan | null, mainId: string | null): boolean =>
    !plan && !fund.reserve && fund.status !== 'REACHED' && !outOfPlanNote(fund) && fund.purchaseType !== 'CREDIT'
    && hasTarget(fund) && !onMain(fund.accountId, mainId);

/**
 * «Снять» у карточки (хвост спринта 9, 5.1): в копилке есть деньги, и они двигаются. НЗ без счёта — уровень, а не
 * отложенное; цель на основной карте переводов не берёт (`TargetFundService.requireMovementDay`).
 */
export const canWithdraw = (fund: TargetFund, mainId: string | null): boolean =>
    Number(fund.currentBalance) > 0 && !(fund.reserve && !fund.accountId) && !onMain(fund.accountId, mainId);

/** Цель на основной карте: взносов у неё нет — переводам некуда уходить. */
export const onMain = (accountId: string | null | undefined, mainId: string | null): boolean =>
    !!accountId && accountId === mainId;

/** Ответ ручки `GET /funds/contributions/preview` — те же числа, что запишут взносы (`SandboxLayout.GoalContributions`). */
export interface GoalContributions {
    monthly: number;
    day: number;
    onIncomeDay: boolean;
    /** 0 — копить нечего или до срока ни одного дня взноса. */
    count: number;
    first: string | null;
    last: string | null;
    /** Последний взнос — с остатком копеек. */
    lastAmount: number;
}

const firstAmount = (c: GoalContributions) => (c.count === 1 ? c.lastAmount : c.monthly);

/** Точка в конце одна: «25 нояб.» уже с точкой, «15 мая» — без. */
const dot = (s: string) => s.replace(/\.?$/, '.');

/** Строка взносов в листе цели (S6-G2): «По 8 000 ₽ в месяц, 25-го — в день зарплаты, 8 взносов до 25 июня.» */
export function previewLine(c: GoalContributions): string {
    if (c.count === 0 || !c.first || !c.last) return 'Взносов не будет: копить уже нечего или до срока нет дня взноса.';
    if (c.count === 1) {
        return dot(`Один взнос — ${fmtAmount(c.lastAmount)} ${fmtDayShort(c.first)}${c.onIncomeDay ? ', в день зарплаты' : ''}`);
    }
    return `По ${fmtAmount(c.monthly)} в месяц, ${c.day}-го${c.onIncomeDay ? ' — в день зарплаты' : ''}, `
        + `${c.count} ${ruPlural(c.count, ['взнос', 'взноса', 'взносов'])} до ${fmtDayMonth(c.last)}.`;
}

/**
 * Что станет со «Свободно» (п. 7; S6-G2). Взнос раньше дохода уменьшает «Свободно до дохода»; взнос в день дохода
 * платится из него и «Свободно» до него не двигает — он уменьшает следующий срок.
 *
 * @param nextEnd   конец «Свободно до …» — день ближнего дохода
 * @param secondEnd конец срока «2-й доход»; нет — второй фразы нет
 */
export function freeLine(c: GoalContributions, nextEnd: string, secondEnd: string | null): string | null {
    if (c.count === 0 || !c.first) return null;
    const sum = fmtNum(firstAmount(c));
    const first = fmtDayShort(c.first);
    if (c.first < nextEnd) return dot(`«Свободно» до ${fmtDayShort(nextEnd)} станет на ${sum} меньше: первый взнос — ${first}`);
    const head = dot(`«Свободно» до ${fmtDayShort(nextEnd)} не изменится: первый взнос — ${first}`
        + `${c.onIncomeDay && c.first === nextEnd ? ', в день зарплаты' : ''}`);
    return secondEnd && c.first < secondEnd ? `${head} До ${fmtDayShort(secondEnd)} свободных будет на ${sum} меньше.` : head;
}

/** «полгода», «год» — срок на `months` месяцев вперёд; в коротком месяце — его последний день. */
export function termDate(today: string, months: number): string {
    const [y, m, d] = today.split('-').map(Number);
    const total = m - 1 + months;
    const year = y + Math.floor(total / 12);
    const month = total % 12 + 1;
    const day = Math.min(d, new Date(year, month, 0).getDate());
    return `${year}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

/** Подсказка «Целей» у того, у кого целей нет (п. 9; S6-G3). Не хватает — откладывать не из чего, подсказки нет. */
export function emptyHint(p: PocketResponse | null): string | null {
    if (!p || pocketState(p) !== 'ok' || p.pocket <= 0) return null;
    return `После плана до ${fmtDayShort(p.horizon.endDate)} остаётся ${fmtAmount(p.pocket)}`;
}
