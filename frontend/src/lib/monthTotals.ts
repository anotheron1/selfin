import type {
    Account, AnalyticsReport, BalanceCheckpoint, CategoryPlanFact, CategoryProgressBar, CreditPurchase, EventType, FinancialEvent,
    Priority, PriorityBreakdown, TargetFund,
} from '../types/api';
import { fmtAmount, fmtDayShort, fmtNum } from './format';
import { expectationGroups } from './journalSections';
import { cardHistory } from './moneyCard';
import { moneyGroups } from './moneyGroups';
import type { MonthState } from './months';
import { differenceSign } from './planFact';
import { PRIORITY_DOT_CONFIG } from './priority';
import { ruPlural } from './plural';

/**
 * «Итоги месяца» — счёт экрана (срез 5, пп. 5–14; решения 66, 67, 70, 71; доски S5-B1, S5-W1, S5-X1, S5-D1, S5-D2,
 * S5-W2, S5-E2, S5-W4). Правило, а не вид: экран только рисует. Числа «Пришло», «Ушло» и строк — с сервера
 * (`/analytics/report`); записи месяца (`/events`) — имена, даты, копилки, брони впереди и график по дням. Оба ответа
 * без хотелок вне плана (Р4), покупка «в кредит» в «Ушло» не входит (решение 67).
 */

export interface Pair { fact: number; plan: number }
export interface Totals { income: Pair; out: Pair; saved: Pair }

/** Копейки без шума плавающей точки: 70 000,10 − 60 000,05 − 10 000,05 — ноль, а не 1e-12. */
const cents = (n: number) => Math.round(n * 100) / 100;

/** Покупка «в кредит» — с суммой: отметка у записи без суммы ничего не купила (то же правило у сервера, `byCredit`). */
const isCreditPurchase = (e: FinancialEvent) => !!e.onCredit && e.factAmount != null;

const nameOf = (e: FinancialEvent) => (e.description?.trim() || e.categoryName);

/** Записи строки: всё с суммой записи — запись и план, закрытый суммой в себе (ANO-25), — кроме покупки в кредит. */
const recordsOf = (events: FinancialEvent[], category: string, type: EventType) => events.filter(e =>
    e.categoryName === category && e.type === type && e.factAmount != null && !isCreditPurchase(e));

/** План с остатком: не закрыт ни записями, ни суммой в себе. */
const openPlan = (e: FinancialEvent) => e.eventKind === 'PLAN' && e.factAmount == null && e.status !== 'EXECUTED'
    && (e.plannedAmount ?? 0) - (e.linkedFactsAmount ?? 0) > 0;

export function monthTotals(r: AnalyticsReport): Totals {
    const saved = r.planFact.categories.filter(c => c.type === 'FUND_TRANSFER');
    return {
        income: { fact: r.planFact.totalFactIncome, plan: r.planFact.totalPlannedIncome },
        out: { fact: r.planFact.totalFactExpense, plan: r.planFact.totalPlannedExpense },
        saved: { fact: cents(saved.reduce((s, c) => s + c.fact, 0)), plan: cents(saved.reduce((s, c) => s + c.planned, 0)) },
    };
}

/** Разница «записано − план» со знаком и без цвета (правило 12): «+3 200», «−600», «±0». */
export function diffWord(fact: number, plan: number): string {
    const d = cents(fact - plan);
    return d === 0 ? '±0' : `${differenceSign(d)}${fmtNum(Math.abs(d))}`;
}

/**
 * Четвёртая фраза — чем кончился месяц (решение 71): пришло минус ушло минус отложено, словами, без минуса и «=»
 * (правило 8), фактом, без оценки (правило 12). Есть только у прошедшего месяца.
 */
export function endPhrase(t: Totals, state: MonthState): { before: string; amount: number | null; after: string } | null {
    if (state !== 'past') return null;
    const d = cents(t.income.fact - t.out.fact - t.saved.fact);
    if (d < 0) return { before: 'Ушло и отложено на', amount: -d, after: 'больше, чем пришло.' };
    if (d > 0) return { before: 'Пришло на', amount: d, after: 'больше, чем ушло и отложено.' };
    return { before: 'Пришло ровно столько, сколько ушло и отложено.', amount: null, after: '' };
}

export interface Phrase {
    lead: string;
    amount: number;
    /** После тире: «по плану 75 000», «Аренда — сегодня». */
    tail: string;
    /** Разница прошедшего месяца — только на 1440 (решение 71): на 390 она в итогах плашек. */
    diff: string | null;
}

/**
 * Итог фразами (п. 5): пришло, ушло, отложено — у каждой «по плану». Месяц идёт (решение 70) — без разницы, «по плану на
 * месяц», доходы впереди и «Впереди по плану ещё …» с бронями. Без дохода и отложенного — их фраз нет.
 */
export function summaryPhrases(t: Totals, state: MonthState,
    x: { incomeAhead: string; ahead: number; bookings: string }): Phrase[] {
    const past = state === 'past';
    const say = (lead: string, p: Pair, onMonth = false, extra = ''): Phrase => ({
        lead, amount: p.fact,
        tail: p.plan > 0 ? `по плану ${onMonth && !past ? 'на месяц ' : ''}${fmtNum(p.plan)}${extra ? `; ${extra}` : ''}` : 'без плана',
        diff: past && p.plan > 0 ? diffWord(p.fact, p.plan) : null,
    });
    const out: Phrase[] = [];
    if (t.income.fact !== 0 || t.income.plan > 0) out.push(say('Пришло', t.income, false, past ? '' : x.incomeAhead));
    out.push(say('Ушло', t.out, true));
    if (t.saved.fact !== 0 || t.saved.plan > 0) out.push(say('Отложено', t.saved));
    if (state === 'now' && x.ahead > 0) out.push({ lead: 'Впереди по плану ещё', amount: x.ahead, tail: x.bookings, diff: null });
    return out;
}

/** Две полосы 1440 (решение 71), доли от большей: «пришло» и «ушло и отложено»; черта — конец «пришло». */
export function inOutBars(t: Totals): { income: number; out: number; saved: number; over: number | null } {
    const saved = Math.max(0, t.saved.fact);
    const max = Math.max(t.income.fact, t.out.fact + saved);
    const pct = (v: number) => (max > 0 ? 100 * v / max : 0);
    const over = cents(t.out.fact + t.saved.fact - t.income.fact);
    return { income: pct(t.income.fact), out: pct(t.out.fact), saved: pct(saved), over: over > 0 ? over : null };
}

export type KindKey = 'bron' | 'ozh' | 'hot';
const KIND_OF: Record<Priority, KindKey> = { HIGH: 'bron', MEDIUM: 'ozh', LOW: 'hot' };
export const kindOf = (p: Priority): KindKey => KIND_OF[p];

/**
 * Две полосы «Куда ушло» по виду (решение 66): по плану — контуром, записано — заливкой. Разбивка сервера — по виду
 * записей, как кружки журнала (решение 41). Вида без плана и записей нет ни в полосе, ни в подписи.
 */
export function kindStrips(b: PriorityBreakdown) {
    const all = ([['HIGH', b.highPlanned, b.highFact], ['MEDIUM', b.mediumPlanned, b.mediumFact], ['LOW', b.lowPlanned, b.lowFact]] as const)
        .filter(([, p, f]) => p !== 0 || f !== 0);
    const plan = cents(all.reduce((s, [, p]) => s + p, 0));
    const fact = cents(all.reduce((s, [, , f]) => s + f, 0));
    const max = Math.max(plan, fact);
    const pct = (v: number) => (max > 0 ? 100 * Math.max(0, v) / max : 0);
    return {
        plan, fact,
        kinds: all.map(([p, planned, f]) => ({
            kind: KIND_OF[p], word: PRIORITY_DOT_CONFIG[p].plural.toLowerCase(), plan: planned, fact: f, planPct: pct(planned), factPct: pct(f),
        })),
    };
}

/** До пяти записей и «и ещё N» — правило бывшего «По категориям за месяц». */
export function recordNames(names: string[]): string {
    const unique = [...new Set(names.map(s => s.trim()).filter(Boolean))];
    const shown = unique.slice(0, 5);
    return [...shown, ...(unique.length > shown.length ? [`и ещё ${unique.length - shown.length}`] : [])].join(' · ');
}

const joinAnd = (xs: string[]) => (xs.length < 2 ? xs.join('') : `${xs.slice(0, -1).join(', ')} и ${xs[xs.length - 1]}`);

/** «сегодня», «12 окт.», «10 и 25 окт.», «сегодня, 19 и 26 нояб.» — даты одного месяца. */
export function datesWord(dates: string[], today: string): string {
    const unique = [...new Set(dates)].sort();
    const others = unique.filter(d => d !== today);
    const days = others.map(d => String(Number(d.slice(8, 10))));
    if (days.length > 0) days[days.length - 1] = fmtDayShort(others[others.length - 1]);
    return joinAnd([...(unique.includes(today) ? ['сегодня'] : []), ...days]);
}

/** Записи без названий под строкой — датами, как «10 и 25 окт.» доски S5-X1; дней больше пяти — числом записей. */
function recordDates(records: FinancialEvent[], today: string): string {
    const dates = records.map(e => e.date!).filter(Boolean);
    return new Set(dates).size > 5
        ? `${records.length} ${ruPlural(records.length, ['запись', 'записи', 'записей'])}`
        : datesWord(dates, today);
}

/** Не больше `max`, остальное — «и ещё N». */
const capped = (xs: string[], max: number) =>
    xs.length > max ? `${xs.slice(0, max).join(', ')} и ещё ${xs.length - max}` : xs.join(', ');

/** Плановые строки впереди одним списком по именам: «Аренда — сегодня, Связь — 15 и 25 нояб.». */
function aheadOf(plans: FinancialEvent[], today: string): string {
    const byName = new Map<string, string[]>();
    for (const e of plans.filter(p => openPlan(p) && p.date != null && p.date >= today)) {
        byName.set(nameOf(e), [...(byName.get(nameOf(e)) ?? []), e.date!]);
    }
    return capped([...byName].map(([name, dates]) => `${name} — ${datesWord(dates, today)}`), 3);
}

export interface TotalsRow {
    name: string;
    type: EventType;
    priority: Priority;
    fact: number;
    plan: number;
    /** Записей нет — прочерк вместо суммы (п. 7). */
    dash: boolean;
    /** Под строкой: план, разница или «к концу ~», записи, «впереди: …», «и … частями — ниже». */
    note: string;
    forecast: number | null;
    credit: number;
}

/**
 * Строки «Куда ушло» и «Откуда пришло» (пп. 5, 7): от большей суммы к меньшей, без записей — по плану. Прошедший месяц —
 * разница со знаком; идущий — без неё (решение 70), «к концу ~» у категорий с прогнозом, «впереди: …» у строк без записей.
 * «обычно ~» (П8, 3.3) — у ожиданий прошедшего месяца, после разницы, перед записями; число — `usual` (lib/planHints).
 */
export function totalsRows(r: AnalyticsReport, events: FinancialEvent[], type: 'EXPENSE' | 'INCOME', state: MonthState,
    today: string, bars: CategoryProgressBar[], usual?: (category: string) => number | null): TotalsRow[] {
    const own = r.planFact.categories.filter(c => c.type === type);
    // Категория, где только покупки в кредит, строки в отчёте не имеет (PR 1) — её пометке нужна строка; вид — записи.
    const creditOnly = type === 'EXPENSE'
        ? [...new Set(r.creditPurchases.map(p => p.categoryName))].filter(name => !own.some(c => c.categoryName === name))
            .map((name): CategoryPlanFact => ({ categoryName: name, type, planned: 0, fact: 0, delta: 0,
                priority: events.find(e => e.categoryName === name && isCreditPurchase(e))?.priority ?? 'MEDIUM' }))
        : [];
    return [...own, ...creditOnly].map((c): TotalsRow => {
        const records = recordsOf(events, c.categoryName, type);
        const named = recordNames(records.map(e => e.description ?? ''));
        const bar = state === 'now' && type === 'EXPENSE' ? bars.find(b => b.categoryName === c.categoryName) : undefined;
        const forecast = bar?.forecastEnabled && bar.projectionAmount != null ? bar.projectionAmount : null;
        const credit = cents(r.creditPurchases.filter(p => p.categoryName === c.categoryName && type === 'EXPENSE')
            .reduce((s, p) => s + p.amount, 0));
        const ahead = c.fact === 0 && state !== 'past'
            ? aheadOf(events.filter(e => e.categoryName === c.categoryName && e.type === type), today) : '';
        const usually = state === 'past' && type === 'EXPENSE' && c.priority === 'MEDIUM' ? usual?.(c.categoryName) ?? null : null;
        const note = [
            c.planned > 0 ? `план ${fmtNum(c.planned)}` : 'без плана',
            state === 'past' && c.planned > 0 ? diffWord(c.fact, c.planned) : null,
            usually != null ? `обычно ~${fmtNum(usually)}` : null,
            forecast != null ? `к концу ~${fmtNum(forecast)}` : null,
            named || recordDates(records, today) || null,
            ahead ? `впереди: ${ahead}` : null,
            credit > 0 ? `и ${fmtAmount(credit)} частями — ниже` : null,
        ].filter(Boolean).join(' · ');
        return {
            name: c.categoryName, type, priority: c.priority, fact: c.fact, plan: c.planned, dash: c.fact === 0, note, forecast, credit,
        };
    }).sort((a, b) => b.fact - a.fact || b.plan - a.plan || a.name.localeCompare(b.name, 'ru'));
}

/** «Впереди по плану ещё …» (п. 7): по категориям расходов «план минус записано», где больше нуля, — перерасход одной не ест план другой. */
export const aheadOfPlan = (r: AnalyticsReport): number =>
    cents(r.planFact.categories.filter(c => c.type === 'EXPENSE').reduce((s, c) => s + Math.max(0, c.planned - c.fact), 0));

const when = (date: string, today: string) => (date === today ? 'сегодня' : fmtDayShort(date));

/** Брони впереди (п. 7): расход-бронь с датой от сегодня и без записи — «Аренда — сегодня, Связь — 15 нояб.». */
export function bookingsAhead(events: FinancialEvent[], today: string): string {
    const rows = events.filter(e => e.eventKind === 'PLAN' && e.type === 'EXPENSE' && e.priority === 'HIGH' && e.date != null
        && e.date >= today && e.linkedFactsCount === 0 && openPlan(e));
    return capped(rows.sort((a, b) => (a.date! < b.date! ? -1 : a.date! > b.date! ? 1 : 0))
        .map(e => `${nameOf(e)} — ${when(e.date!, today)}`), 4);
}

/** Доходы впереди у «Пришло» (п. 7): «45 000 — 25 нояб.»; частично полученный — остатком. */
export function incomeAhead(events: FinancialEvent[], today: string): string {
    const rows = events.filter(e => e.type === 'INCOME' && e.date != null && e.date >= today && openPlan(e));
    return capped(rows.sort((a, b) => (a.date! < b.date! ? -1 : a.date! > b.date! ? 1 : 0))
        .map(e => `${fmtNum((e.plannedAmount ?? 0) - (e.linkedFactsAmount ?? 0))} — ${when(e.date!, today)}`), 3);
}

/** «Отложено в копилки» — по копилкам из записей месяца; строки нет, если ничего не отложено. */
export function beyondSaved(events: FinancialEvent[]): { total: number; note: string } | null {
    const funds = new Map<string, Pair>();
    for (const e of events.filter(x => x.type === 'FUND_TRANSFER')) {
        const name = e.targetFundName ?? 'Копилка';
        const p = funds.get(name) ?? { fact: 0, plan: 0 };
        funds.set(name, { fact: p.fact + (e.factAmount ?? 0), plan: p.plan + (e.eventKind === 'PLAN' ? e.plannedAmount ?? 0 : 0) });
    }
    const moved = [...funds].filter(([, p]) => cents(p.fact) !== 0);
    if (moved.length === 0) return null;
    return {
        total: cents(moved.reduce((s, [, p]) => s + p.fact, 0)),
        note: moved.map(([name, p]) => `${name} ${fmtNum(p.fact)} · ${p.plan > 0 ? `план ${fmtNum(p.plan)}` : 'без плана'}`).join('; '),
    };
}

/** «Куплено частями» (решения 67, 72) — из списка отчёта; строки нет без покупок. */
export function beyondCredit(list: CreditPurchase[]): { total: number; note: string } | null {
    if (list.length === 0) return null;
    const items = list.map(p => (p.description?.trim() ? `${p.description.trim()}, «${p.categoryName}»` : `«${p.categoryName}»`));
    const shown = items.length > 3 ? `${items.slice(0, 3).join('; ')} и ещё ${items.length - 3}` : items.join('; ');
    return { total: cents(list.reduce((s, p) => s + p.amount, 0)), note: `${shown}. Возвращаешь платежами — они в «Ушло» своего месяца.` };
}

/**
 * Пустой месяц (п. 8): `new` — текущий месяц нового человека (его первый, записей нет; S5-W4); `before` — раньше первой
 * строки (S5-E2); `none` — прошедший месяц без записей. Идущий месяц давнего человека и будущий — обычный экран.
 */
export function totalsEmpty(p: { month: string; today: string; firstRowDate: string | null; recorded: boolean }): 'new' | 'before' | 'none' | null {
    if (p.recorded) return null;
    const current = p.today.slice(0, 7);
    const first = p.firstRowDate?.slice(0, 7) ?? null;
    // Текущий — раньше «до первой строки»: первая строка нового человека бывает планом следующего месяца (ревью #258).
    if (p.month === current) return first == null || first >= current ? 'new' : null;
    if (first && p.month < first) return 'before';
    return p.month < current ? 'none' : null;
}

/** Точки графика по дням: день и сумма нарастающим итогом. */
export interface DaySeries { days: number; fact: [number, number][]; plan: [number, number][] }

/**
 * «По дням» (пп. 10, 11): записанное нарастающим итогом и план ступенями по дате строки. С категорией — лист категории,
 * без неё — «<месяц> по дням»: все категории типа. Покупки в кредит и переводы в копилку — не здесь.
 */
export function dayPoints(events: FinancialEvent[], month: string, type: 'EXPENSE' | 'INCOME', category?: string): DaySeries {
    const [y, m] = month.split('-').map(Number);
    const mine = events.filter(e => e.type === type && e.date != null && e.date.startsWith(month)
        && (category == null || e.categoryName === category));
    const cumulative = (pick: (e: FinancialEvent) => number | null): [number, number][] => {
        const byDay = new Map<number, number>();
        for (const e of mine) {
            const v = pick(e);
            if (v != null) byDay.set(Number(e.date!.slice(8, 10)), (byDay.get(Number(e.date!.slice(8, 10))) ?? 0) + v);
        }
        let sum = 0;
        return [...byDay].sort((a, b) => a[0] - b[0]).map(([d, v]) => [d, cents(sum += v)]);
    };
    return {
        days: new Date(y, m, 0).getDate(),
        fact: cumulative(e => (isCreditPurchase(e) ? null : e.factAmount)),
        plan: cumulative(e => (e.eventKind === 'PLAN' ? e.plannedAmount : null)),
    };
}

/** Вид листа (пп. 12, 13): ожидание со строками в месяце — неделями; бронь, хотелка и ожидание без строк — по именам. */
export const sheetKind = (priority: Priority, weeks: number): 'weeks' | 'pairs' =>
    priority === 'MEDIUM' && weeks > 0 ? 'weeks' : 'pairs';

export interface NamePair { name: string; amount: string; sub: string; ahead: boolean }

/**
 * План и записи рядом по имени (решение 32, S5-D1): запись к плану — к своему плану под любым названием, без связи — к
 * плану с тем же названием; остальные — сами по себе, «без плана».
 */
export function namePairs(events: FinancialEvent[], category: string, type: EventType, today: string): NamePair[] {
    const mine = events.filter(e => e.categoryName === category && e.type === type && !isCreditPurchase(e));
    const key = (e: FinancialEvent) => nameOf(e).toLowerCase();
    const plans = new Map(mine.filter(e => e.eventKind === 'PLAN').map(e => [e.id, e] as const));
    const groups = new Map<string, { name: string; plan: number; recorded: number; planDates: string[]; dates: string[] }>();
    for (const e of [...plans.values(), ...mine.filter(x => x.eventKind !== 'PLAN')]) {
        const parent = e.parentEventId ? plans.get(e.parentEventId) : undefined;
        const k = key(parent ?? e);
        const g = groups.get(k) ?? { name: nameOf(parent ?? e), plan: 0, recorded: 0, planDates: [], dates: [] };
        if (e.eventKind === 'PLAN') { g.plan += e.plannedAmount ?? 0; if (e.date) g.planDates.push(e.date); }
        if (e.factAmount != null) { g.recorded += e.factAmount; if (e.date) g.dates.push(e.date); }
        groups.set(k, g);
    }
    return [...groups.values()].sort((a, b) => b.recorded - a.recorded || b.plan - a.plan).map((g): NamePair => {
        const ahead = g.recorded === 0 && g.planDates.some(d => d >= today);
        return {
            name: g.name,
            amount: g.dates.length > 0 ? fmtAmount(cents(g.recorded)) : ahead ? 'впереди' : '—',
            sub: g.plan > 0
                ? `по плану ${fmtNum(cents(g.plan))} · ${g.dates.length > 0 ? `записано ${datesWord(g.dates, today)}` : datesWord(g.planDates, today)}`
                : `без плана · ${datesWord(g.dates, today)}`,
            ahead,
        };
    });
}

export interface WeekLine { label: string; plan: string; amount: string; ahead: boolean }

/** Ожидание по неделям (п. 13, S5-D2, S5-W2) — недели правилом журнала: строка ожидания и что к ней записано. */
export function categoryWeeks(events: FinancialEvent[], category: string, year: number, month: number, today: string): WeekLine[] {
    const group = expectationGroups(events, year, month, today)
        .find(g => g.first.type !== 'FUND_TRANSFER' && g.first.categoryName === category);
    return (group?.weeks ?? []).map(w => {
        const ahead = !w.past && !w.current && w.recorded === 0;
        return {
            label: w.current ? `${w.range} · идёт` : w.range,
            plan: `по плану ${fmtNum(w.planned)}`,
            amount: w.recorded > 0 ? fmtAmount(w.recorded) : ahead ? 'впереди' : '—',
            ahead,
        };
    });
}

/** Шапка листа: «октябрь · бронь», «по плану 25 000 · +3 200»; ожидание — «около», идущий месяц — без разницы. */
export function sheetHead(row: Pick<TotalsRow, 'type' | 'priority' | 'fact' | 'plan' | 'forecast'>, state: MonthState, monthName: string) {
    const kind = row.type === 'INCOME' ? 'доход' : PRIORITY_DOT_CONFIG[row.priority].name.toLowerCase();
    const going = state === 'now' ? ` · месяц идёт${row.forecast != null ? `, к концу ~${fmtNum(row.forecast)}` : ''}` : '';
    return {
        sub: `${monthName} · ${kind}${going}`,
        plan: row.plan > 0
            ? `по плану ${row.priority === 'MEDIUM' && row.type === 'EXPENSE' ? 'около ' : ''}${fmtNum(row.plan)}${state === 'past' ? ` · ${diffWord(row.fact, row.plan)}` : ''}`
            : 'без плана',
    };
}

export interface BigSpend { id: string; name: string; category: string; priority: Priority; amount: number; date: string }

/**
 * «Крупное — кроме броней» (П8, 3.4): пять самых крупных записей расхода, вид которых — не бронь. Вид — у самой записи, как
 * её кружок (решение 41): «Леруа» ожиданием в «Жилье и быте» входит, «Аренда» — нет. Покупки частями и переводы в копилки
 * не в «Ушло» — и не здесь. При равных суммах — раньше по дате.
 */
export function largest(events: FinancialEvent[]): BigSpend[] {
    return events.filter(e => e.type === 'EXPENSE' && e.factAmount != null && e.date != null && !isCreditPurchase(e) && e.priority !== 'HIGH')
        .sort((a, b) => b.factAmount! - a.factAmount! || a.date!.localeCompare(b.date!))
        .slice(0, 5)
        .map(e => ({ id: e.id, name: nameOf(e), category: e.categoryName, priority: e.priority, amount: e.factAmount!, date: e.date! }));
}

export interface BalanceLine { name: string; value: string; note: string }

/** «1 и 28 окт.», «28 сент. и 12 нояб.», одна дата — «28 окт.». */
const twoDates = (a: string, b: string) => (a === b ? fmtDayShort(b)
    : `${a.slice(0, 7) === b.slice(0, 7) ? Number(a.slice(8)) : fmtDayShort(a)} и ${fmtDayShort(b)}`);

/**
 * «Остатки — из банка» (П8, 3.5): живые карты с обновлением остатка в месяце, в порядке «Денег». «было» — последнее
 * обновление не позже 1-го числа, а без него — первое в месяце; «стало» — последнее в месяце; одно обновление — одно
 * число. Долг кредитки — от лимита банка, как на листе карты (`creditDebtAt`). Сам лимит в подписи не стоит: раздел 2
 * спеки и сторож словаря этого слова в текстах П8 не пускают. С записями не сверяется (правило 5), цветом не выделяется
 * (правило 12).
 */
export function monthBalances(accounts: Account[], checkpoints: BalanceCheckpoint[], funds: TargetFund[], month: string): BalanceLine[] {
    const g = moneyGroups(accounts, []);
    const order = [...(g.primary ? [g.primary] : []), ...g.credits, ...g.together, ...g.spending, ...g.savings];
    return order.flatMap((a): BalanceLine[] => {
        const all = cardHistory(checkpoints, a.id);
        const inMonth = all.filter(c => c.date.startsWith(month));
        if (inMonth.length === 0) return [];
        const was = all.filter(c => c.date <= `${month}-01`).at(-1) ?? inMonth[0];
        const now = inMonth[inMonth.length - 1];
        const limit = a.kind === 'CREDIT' ? a.creditLimit : null;
        const num = (c: BalanceCheckpoint) => (limit != null ? `долг ${fmtNum(Math.max(0, limit - c.amount))}` : fmtNum(c.amount));
        const pots = funds.filter(f => f.accountId === a.id).map(f => `«${f.name}»`);
        return [{
            name: a.name,
            value: was.id === now.id ? num(now) : `${num(was)} → ${num(now)}`,
            note: [`обновлено ${twoDates(was.date, now.date)}`, pots.length > 0 ? `${pots.length === 1 ? 'копилка' : 'копилки'} ${pots.join(', ')}` : null]
                .filter(Boolean).join(' · '),
        }];
    });
}
