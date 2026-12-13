import type { FinancialEvent } from '../types/api';
import { fmtDayShort, fmtRub } from './format';
import { trajectoryShift } from './quickAdd';

/**
 * Запись к плану — «своё» и «Оплачено» брони раньше сверки (срез 3 п. 3, решения 32 и 52; доски S3-F6, S3-F9,
 * S3-F9b, S3-F6b). Сумма плана подставлена остатком; записано меньше остатка брони — выбор: «Доплачу позже» по
 * умолчанию держит остаток бронью (правило 11: ошибка занижает «Свободно», а не завышает), «Больше не нужно» закрывает
 * бронь на заплаченном (`closePlan`).
 */

/** Сколько по плану ещё не записано. */
export const planRest = (p: FinancialEvent) => Math.max(0, (p.plannedAmount ?? 0) - (p.linkedFactsAmount ?? 0));

/** Что делать с остатком брони: «Доплачу позже» или «Больше не нужно». */
export type RestChoice = 'later' | 'close';

/** Вопрос об остатке — только у брони и только когда записано меньше остатка: ожидание и так не держится после даты. */
export function restQuestion(p: FinancialEvent, amount: number | null): { rest: number; options: [string, string] } | null {
    const rest = planRest(p);
    if (p.priority !== 'HIGH' || amount == null || amount <= 0 || amount >= rest) return null;
    return { rest: rest - amount, options: p.type === 'INCOME' ? ['Придут позже', 'Больше не жду'] : ['Доплачу позже', 'Больше не нужно'] };
}

/** Признак в запросе — только если вопрос стоит и выбрано «Больше не нужно». */
export const closePlanOf = (p: FinancialEvent, amount: number | null, choice: RestChoice): true | undefined =>
    restQuestion(p, amount) && choice === 'close' ? true : undefined;

/**
 * Строка над кнопкой у брони расхода (S3-F9, S3-F9b): что будет с остатком. У дохода и не брони — нет. Бронь с датой
 * не позже сверки «Свободно» не держит (сверка уже её съела), и обещать «вернутся» нечего — строки нет (ревью Codex #235).
 */
export function ownEffect(p: FinancialEvent, amount: number | null, choice: RestChoice, checkpointDate?: string | null,
                          paidOn?: string, pocket?: { horizonEnd: string; trajectory: { date: string; balance: number }[] }): string | null {
    if (p.priority !== 'HIGH' || p.type !== 'EXPENSE' || amount == null || amount <= 0) return null;
    if (checkpointDate != null && p.date != null && p.date <= checkpointDate) return null;
    // Оплата раньше сверки уже в остатке банка — освободится больше, чем остаток после неё (ревью Codex #235): строки нет.
    if (checkpointDate != null && paidOn && paidOn < checkpointDate) return null;
    // Бронь за концом расчёта «Свободно» не держит — «вернутся» не про неё (ревью Codex #235).
    if (pocket && p.date != null && p.date > pocket.horizonEnd) return null;
    const rest = planRest(p);
    const q = restQuestion(p, amount);
    if (q && choice === 'later') return `Остальные ${fmtRub(q.rest)} держатся бронью, пока не доплатишь или не обновишь остаток.`;
    if (!q && amount === rest) return 'Бронь оплачена целиком.';
    // Запись уменьшает остаток с даты оплаты, бронь перестаёт держать весь остаток со своей даты; «Свободно» меняется на
    // сдвиг минимума траектории — бронь после минимума его не поднимает (ревью Codex #235).
    const d = trajectoryShift(pocket?.trajectory, pocket?.horizonEnd, [{ from: paidOn ?? '', by: -amount }, { from: p.date ?? '', by: rest }]);
    const free = d === 0 ? '«Свободно» не изменится' : d > 0 ? `«Свободно» больше на ${fmtRub(d)}` : `«Свободно» меньше на ${fmtRub(-d)}`;
    if (!q) return d === rest - amount ? `Бронь оплачена; сверх неё — «Свободно» меньше на ${fmtRub(amount - rest)}.` : `Бронь оплачена; ${free}.`;
    const head = `Бронь закроется на ${fmtRub(amount + (p.linkedFactsAmount ?? 0))}`;
    return d === q.rest ? `${head} — остальные ${fmtRub(q.rest)} вернутся в «Свободно».` : `${head} — ${free}.`;
}

/**
 * Строка над кнопкой у явного ожидания (`PlanFactSheet`, `priority === 'MEDIUM'`): куда пойдёт запись и что будет со
 * «Свободно» с учётом пройденной даты (прошедшее ожидание не держится) и записи сверх остатка строки (лишнее уменьшает
 * «Свободно» сразу). Доход и перевод в копилку называют целевую строку без обещания дельты «Свободно».
 * Возвращает также короткую строку для `UndoToast` после записи.
 */
export function expectationOwnEffect(
    p: FinancialEvent,
    name: string,
    amount: number | null,
    today: string,
    checkpointDate?: string | null,
    paidOn?: string,
    pocket?: { horizonEnd: string; trajectory: { date: string; balance: number }[] } | null,
): { line: string; after: string | null } | null {
    if (p.priority !== 'MEDIUM' || amount == null || amount <= 0) return null;
    if (p.type === 'INCOME') return { line: `Поступление встанет к ожиданию «${name}».`, after: null };
    if (p.type === 'FUND_TRANSFER') return { line: `Перевод встанет к ожиданию «${name}».`, after: null };
    if (!pocket) return { line: `Трата встанет к ожиданию «${name}».`, after: null };

    const before = checkpointDate != null && paidOn != null && paidOn !== '' && paidOn < checkpointDate;
    // Прошедшее ожидание или ожидание за концом расчёта «Свободно» не держится — остаток к снятию равен 0.
    const held = p.date != null && p.date >= today && p.date <= pocket.horizonEnd;
    const rest = held ? planRest(p) : 0;
    const delta = trajectoryShift(pocket.trajectory, pocket.horizonEnd, [
        ...(before ? [] : [{ from: today, by: -amount }]),
        ...(rest > 0 ? [{ from: p.date!, by: Math.min(amount, rest) }] : []),
    ]);
    const free = delta === 0 ? '«Свободно» не изменится'
        : delta > 0 ? `«Свободно» больше на ${fmtRub(delta)}`
            : `«Свободно» меньше на ${fmtRub(-delta)}`;
    const after = delta === 0 ? '«Свободно» не изменилось.'
        : delta > 0 ? `«Свободно» больше на ${fmtRub(delta)}.`
            : `«Свободно» меньше на ${fmtRub(-delta)}.`;
    return { line: `Трата встанет к ожиданию «${name}» — ${free}.`, after };
}

/**
 * Бронь с датой раньше последней сверки (S3-F6b): деньги могли уйти и до сверки, и после — дату не угадать
 * (lib/quickClose, askDate). Вместо поля даты — «До — дата плана», «После — сегодня» и «Другая дата».
 */
export const askDateChoices = (p: FinancialEvent, today: string) => [
    { value: p.date!, label: `До — ${fmtDayShort(p.date!)}` },
    { value: today, label: 'После — сегодня' },
];

/** Бронь старше сверки движок не держит: «до» — деньги уже в остатке; «после» — остаток станет меньше (больше). */
export const askDateNote = (p: FinancialEvent, amount: number) =>
    `До — значит, они уже в остатке, и «Свободно» не изменится. После — «Свободно» станет ${p.type === 'INCOME' ? 'больше' : 'меньше'} на ${fmtRub(amount)}.`;
