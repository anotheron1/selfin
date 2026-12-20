import { periodRange } from './periodRange';
import { fmtNum } from './format';
import { monthWord, type Phrase } from './years';
import { planHintsClosed, roundUsual, type PlanHint, type Usual } from './planHints';
import type { HintsSettings, MultiMonthReport, MultiMonthRow, MultiMonthRowType } from '../types/api';

/**
 * «По месяцам» — третья вкладка «Журнала» (срез 5, пп. 15–18; решения 68, 69). Месяц — с нуля, как у MonthPicker.
 * Месяцы до первой записи режет сервер (п. 4): фронт рисует ровно `months` отчёта и их не досчитывает.
 */
export type MonthsPeriod = '3m' | '6m' | 'year';
export type MonthsView = 'bars' | 'cells';

export const PERIODS: readonly { value: MonthsPeriod; label: string }[] = [
    { value: '3m', label: '3 мес' },
    { value: '6m', label: '6 мес' },
    { value: 'year', label: 'Год' },
];

/** Окно запроса: «3 мес» и «6 мес» кончаются выбранным месяцем, «Год» — январь — декабрь выбранного года. */
export function monthsWindow(period: MonthsPeriod, year: number, month: number): { startDate: string; endDate: string } {
    if (period === 'year') return { startDate: `${year}-01-01`, endDate: `${year}-12-31` };
    return periodRange(period === '3m' ? 3 : 6, new Date(year, month, 1));
}

const monthName = (year: number, month: number) => new Date(year, month, 1).toLocaleDateString('ru-RU', { month: 'long' });

const monthShort = (year: number, month: number) => new Date(year, month, 1).toLocaleDateString('ru-RU', { month: 'short' });

/**
 * Надпись окна: «май – октябрь 2026», у «Года» — «2026». Через год — короткими именами, «сент. 2026 – февр. 2027»:
 * полными строка не помещается в 390 и страница уезжает вбок (ревью PR 2, замер — 379 px из 358).
 */
export function windowTitle(period: MonthsPeriod, year: number, month: number): string {
    if (period === 'year') return String(year);
    const start = new Date(year, month - (period === '3m' ? 2 : 5), 1);
    return start.getFullYear() === year
        ? `${monthName(year, start.getMonth())} – ${monthName(year, month)} ${year}`
        : `${monthShort(start.getFullYear(), start.getMonth())} ${start.getFullYear()} – ${monthShort(year, month)} ${year}`;
}

/** Вид следует за периодом, значок подменяет до смены периода (решение 69, как календарь «Сегодня»). */
export const monthsView = (period: MonthsPeriod, manual: MonthsView | null): MonthsView =>
    manual ?? (period === 'year' ? 'cells' : 'bars');

/** «Итоги месяца» месяца; с категорией — с её листом (PR 3, до него — итоги месяца). */
export function monthLink(month: string, category?: string): string {
    const q = new URLSearchParams({ month });
    if (category) q.set('category', category);
    return `/analytics?${q}`;
}

/** «2026-10» — из года и месяца с нуля. */
export const ym = (year: number, month: number) => `${year}-${String(month + 1).padStart(2, '0')}`;

/** «октябрь 2026» из «2026-10». */
export const monthLabel = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return `${monthName(y, m - 1)} ${y}`;
};

/** Месяц из адреса «Итогов месяца» (`?month=2026-10`); чужое — `null`, то есть текущий. */
export const monthParam = (raw: string | null): string | null =>
    raw && /^\d{4}-(0[1-9]|1[0-2])$/.test(raw) ? raw : null;

/** Месяц относительно сегодня: прошёл, идёт, впереди. */
export type MonthState = 'past' | 'now' | 'ahead';
export const monthState = (month: string, today: string): MonthState => {
    const now = today.slice(0, 7);
    return month < now ? 'past' : month === now ? 'now' : 'ahead';
};

/**
 * Ступень клетки «Года», 1…5: сколько ушло относительно самой строки (решение 69, в строке — только «меньше — больше»).
 * Шкала — прошедшие месяцы с записями: недописанный идущий месяц её не сжимает, а сам встаёт на неё. Один месяц или
 * одинаковые суммы — средняя ступень. `null` — записей нет или месяц впереди.
 */
export function rowLevels(values: (number | null)[], states: MonthState[]): (number | null)[] {
    const past = values.filter((v, i): v is number => states[i] === 'past' && !!v);
    const lo = Math.min(...past), hi = Math.max(...past);
    return values.map((v, i) => {
        if (!v || states[i] === 'ahead') return null;
        if (!(hi > lo)) return 3;
        return 1 + Math.max(0, Math.min(4, Math.floor((4.99 * (v - lo)) / (hi - lo))));
    });
}

const monthGen = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { day: 'numeric', month: 'long' }).split(' ')[1];
};

/** Первый месяц отчёта позже начала окна — записи начались внутри окна: «марта». Иначе `null`. */
export function firstMonthInside(months: string[], startDate: string): string | null {
    return months.length > 0 && months[0] > startDate.slice(0, 7) ? monthGen(months[0]) : null;
}

// ── П8.2: фразы окна, «на картах», «в среднем», лист категории (спека 2026-12-18-p8-totals-design.md, раздел 4) ──

/** Прошедшие месяцы отчёта: о них фразы окна, «в среднем» и лист категории — идущий месяц не кончился (п. 4.1). */
export const pastMonths = (months: string[], today: string) => months.filter(m => monthState(m, today) === 'past');

const hundreds = (v: number) => Math.round(v / 100) * 100;

/** Среднее за месяцы `past`, до сотен (п. 4.3); месяц без записей — ноль. Прошедших нет — null. */
export function average(row: MultiMonthRow | undefined, past: string[], pick: 'actual' | 'planned' = 'actual'): number | null {
    if (past.length === 0) return null;
    const by = new Map(row?.values.map(v => [v.month, v[pick] ?? 0]) ?? []);
    return hundreds(past.reduce((s, m) => s + (by.get(m) ?? 0), 0) / past.length);
}

const rowOf = (report: MultiMonthReport, type: MultiMonthRowType) => report.rows.find(r => r.type === type);

/**
 * Первая фраза окна: «в месяц в среднем пришло, ушло, отложено». Без переводов в копилки — без «отложено»; так же, если
 * их среднее до сотен — ноль: «отложено 0 ₽» при переводе в 100 ₽ за полгода (tester на копии стенда) читалось странно; и
 * если сняли из копилок больше, чем положили, — снятие пишется переводом с минусом, «отложено −3 000 ₽» не пишется.
 */
export function windowAverages(report: MultiMonthReport, past: string[]): { income: number; out: number; saved: number | null } | null {
    if (past.length === 0) return null;
    const saved = average(rowOf(report, 'TOTAL_FUND_TRANSFER'), past);
    return {
        income: average(rowOf(report, 'TOTAL_INCOME'), past)!,
        out: average(rowOf(report, 'TOTAL_EXPENSE'), past)!,
        saved: saved != null && saved > 0 ? saved : null,
    };
}

/** «Больше всего ушло в октябре — 72 850, меньше всего в мае — 58 200.» — от двух прошедших месяцев. */
export function extremesPhrase(report: MultiMonthReport, past: string[], today: string): Phrase | null {
    if (past.length < 2) return null;
    const out = new Map(rowOf(report, 'TOTAL_EXPENSE')?.values.map(v => [v.month, v.actual ?? 0]) ?? []);
    const vals = past.map(m => ({ m, v: out.get(m) ?? 0 }));
    const hi = vals.reduce((a, b) => (b.v > a.v ? b : a));
    const lo = vals.reduce((a, b) => (b.v < a.v ? b : a));
    if (hi.v === lo.v) return null;
    const current = today.slice(0, 7);
    return {
        lead: `Больше всего ушло в ${monthWord(hi.m, current, 'prep')}\u00a0— ${fmtNum(hi.v)}`,
        rest: `, меньше всего в ${monthWord(lo.m, current, 'prep')}\u00a0— ${fmtNum(lo.v)}.`,
    };
}

/**
 * «На картах» по месяцам из `GET /capital/trajectory` (п. 4.2). Траектория запрашивается по сегодня, поэтому точка
 * прошедшего месяца — его конец, идущего — сегодня. Точку «сегодня» сервер добавляет всегда и по своей дате: в первые
 * минуты месяца она бывает уже в следующем месяце, а у телефона он ещё впереди, — точек впереди телефонного сегодня нет.
 */
export const cardsByMonth = (points: { date: string; cards: number }[], today: string) =>
    new Map(points.filter(p => p.date.slice(0, 7) <= today.slice(0, 7)).map(p => [p.date.slice(0, 7), p.cards]));

/** Точка линии «на картах» у месяца отчёта; впереди точек нет — траектория запрошена по сегодня. */
export const cardsLine = (months: string[], cards: Map<string, number>): (number | null)[] => months.map(m => cards.get(m) ?? null);

/** «На картах к концу октября — 46 200, в конце мая было 32 400.»; идущий месяц в окне — «сейчас»; точка одна — без второй половины. */
export function cardsPhrase(months: string[], cards: Map<string, number>, today: string): Phrase | null {
    const line = cardsLine(months, cards);
    const at = months.filter((_, i) => line[i] != null);
    if (at.length === 0) return null;
    const current = today.slice(0, 7);
    const first = at[0], last = at[at.length - 1];
    const lead = `На картах ${last === current ? 'сейчас' : `к концу ${monthWord(last, current, 'gen')}`}\u00a0— ${fmtNum(cards.get(last)!)}`;
    return first === last
        ? { lead: `${lead}.`, rest: null }
        : { lead, rest: `, в конце ${monthWord(first, current, 'gen')} было ${fmtNum(cards.get(first)!)}.` };
}

/** «Май — октябрь» — плашка фраз над столбцами; один месяц — «Октябрь». */
export function windowPlateTitle(months: string[], today: string): string {
    const current = today.slice(0, 7);
    const word = (m: string) => { const w = monthWord(m, current); return w[0].toUpperCase() + w.slice(1); };
    const first = months[0], last = months[months.length - 1];
    return first === last ? word(first) : `${word(first)} — ${monthWord(last, current)}`;
}

/**
 * Лист категории по месяцам (п. 4.4): «В месяц в среднем 16 700 ₽ — по плану 15 200. В октябре — 17 300.» Месяц —
 * последний прошедший, оба средних — за прошедшие месяцы окна. Плана нет — без «по плану».
 */
export function categoryPhrase(row: MultiMonthRow, past: string[], today: string): { avg: number; rest: string } | null {
    if (past.length === 0) return null;
    const last = past[past.length - 1];
    const plan = average(row, past, 'planned')!;
    const lastActual = row.values.find(v => v.month === last)?.actual ?? 0;
    return {
        avg: average(row, past)!,
        rest: `${plan > 0 ? `\u00a0— по плану ${fmtNum(plan)}` : ''}. В ${monthWord(last, today.slice(0, 7), 'prep')}\u00a0— ${fmtNum(lastActual)}.`,
    };
}

/** Строки листа: прошедшие месяцы окна, свежие сверху — «Октябрь · по плану 15 000», справа записано. */
export const categoryMonths = (row: MultiMonthRow, past: string[]) =>
    past.slice().reverse().map(m => {
        const v = row.values.find(x => x.month === m);
        return { month: m, actual: v?.actual ?? 0, planned: v?.planned ?? 0 };
    });

/**
 * Подсказка к плану в листе категории (4.4): та же, что в «Плане на …» «Итогов» (lib/planHints), если у категории она
 * сейчас есть. «Не сейчас» у той плашки скрывает её и здесь; настройки подсказок не прочлись — подсказки нет, как там.
 */
export function sheetHint(plan: { month: string; hints: PlanHint[]; settings: HintsSettings | null } | null, row: MultiMonthRow): PlanHint | null {
    if (!plan?.settings || row.categoryType !== 'EXPENSE' || planHintsClosed(plan.settings, plan.month)) return null;
    return plan.hints.find(h => h.category === row.label) ?? null;
}

/**
 * Линия «обычно ~17 000 — июль — сентябрь» в листе категории — только вместе с подсказкой (4.4). Месяцы «обычно» — у
 * сегодня; окно в другом году их не содержит — тогда с годом, иначе «июль» прочтётся как июль на графике.
 */
export function usualLabel(u: Usual, today: string, months: string[]): string {
    const first = u.months[0].month, last = u.months[u.months.length - 1].month;
    const year = u.months.every(m => months.includes(m.month)) ? '' : ` ${last.slice(0, 4)}`;
    return `обычно ~${fmtNum(roundUsual(u.avg))}\u00a0— ${monthWord(first, today.slice(0, 7))}\u00a0— ${monthWord(last, today.slice(0, 7))}${year}`;
}
