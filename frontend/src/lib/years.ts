import type { MonthDelta, StrategyTimelinePointDto, WishlistItem, WishlistKind } from '../types/api';
import { composeTimeline } from '../components/wishlist/wishlistUtils';
import { fmtNum } from './format';
import { tryOnDate } from './sandboxMath';
import type { SandboxState } from './sandboxStorage';

/**
 * «На годы вперёд» (срез 6, пп. 19–23; доски S6-YA, S6-YM, S6-YE, S6-X3): фразы, «Только план», лист месяца и
 * примеренное — чистыми функциями. Числа — из `GET /strategy/timeline` как есть: прогноз обычных трат и разброс
 * считает бэк (спека, «Не входит»: новый прогноз).
 */

type Point = StrategyTimelinePointDto;

export type Span = 'year' | 'three';

/** «Год · 3 года» — не запоминается между входами (спека, «Решения, которых нет на досках»). */
export const SPANS = [{ value: 'year', label: 'Год' }, { value: 'three', label: '3 года' }] as const;

/** Сейчас и месяцы вперёд: год — 12, три года — 36. Прошлое — на «По месяцам» (решение 68). */
export function ahead(points: Point[], span: Span): { now: Point; months: Point[] } | null {
    const now = points.find(p => p.phase === 'CURRENT');
    if (!now) return null;
    return { now, months: points.filter(p => p.phase === 'FUTURE').slice(0, span === 'year' ? 12 : 36) };
}

// ── месяц словом ────────────────────────────────────────────────────────────

const NOM = ['январь', 'февраль', 'март', 'апрель', 'май', 'июнь', 'июль', 'август', 'сентябрь', 'октябрь', 'ноябрь', 'декабрь'];
const PREP = ['январе', 'феврале', 'марте', 'апреле', 'мае', 'июне', 'июле', 'августе', 'сентябре', 'октябре', 'ноябре', 'декабре'];
const GEN = ['января', 'февраля', 'марта', 'апреля', 'мая', 'июня', 'июля', 'августа', 'сентября', 'октября', 'ноября', 'декабря'];

const offset = (ym: string, from: string) => {
    const [y, m] = ym.split('-').map(Number);
    const [fy, fm] = from.split('-').map(Number);
    return (y - fy) * 12 + (m - fm);
};

/**
 * «март», «в марте», «журнал марта». Год — только дальше года от текущего месяца: в «Годе» месяцы не повторяются,
 * в «3 годах» без года март не отличить от марта.
 */
export function monthWord(ym: string, current: string, form: 'nom' | 'prep' | 'gen' = 'nom'): string {
    const [y, m] = ym.split('-').map(Number);
    const word = { nom: NOM, prep: PREP, gen: GEN }[form][m - 1];
    return offset(ym, current) > 12 ? `${word} ${y}` : word;
}

/** «Март 2027» — заголовок листа месяца. */
const monthTitle = (ym: string) => {
    const [y, m] = ym.split('-').map(Number);
    return `${NOM[m - 1][0].toUpperCase()}${NOM[m - 1].slice(1)} ${y}`;
};

// ── фразы (п. 19) ───────────────────────────────────────────────────────────

export interface Phrase {
    lead: string;
    rest: string | null;
    /** Ниже НЗ или нуля — песком, без красного (правило 12). */
    sand?: boolean;
}

const round = (n: number) => Math.round(n);
/** «Около»: прогноз на годы точнее тысячи не обещаем (правило 3). */
const thousand = (n: number) => Math.round(n / 1000) * 1000;
const signed = (n: number) => `${n > 0 ? '+' : '−'}${fmtNum(Math.abs(n))}`;

/**
 * «Через год капитал — около 1 548 000: +128 000.» Без прогноза обычных трат (S6-YE) прирост не называется:
 * число выше, чем будет на деле, — «если план не изменится».
 */
export function capitalPhrase(now: Point, months: Point[], span: Span, forecast: boolean): Phrase {
    const end = months.at(-1) ?? now;
    const about = thousand(end.capital);
    const diff = about - thousand(now.capital);
    const tail = !forecast ? ', если план не изменится.' : diff === 0 ? ', как сейчас.' : `: ${signed(diff)}.`;
    return {
        lead: `Через ${span === 'year' ? 'год' : '3 года'} капитал — около ${fmtNum(about)}${tail}`,
        rest: forecast
            ? `Сейчас ${fmtNum(round(now.capital))}: что есть минус что должен, по плану и обычным тратам.`
            : `Сейчас ${fmtNum(round(now.capital))} — с «Денег»: что есть минус что должен.`,
    };
}

/** Строки трат, которые записаны планом, — без прогноза обычных трат. */
const planned = (p: Point) => (p.breakdown?.expenseItems ?? []).filter(i => !i.isPredicted);

/** Ниже НЗ или нуля — месяц, где не хватает подушки. Ровно НЗ — не ниже. НЗ не бывает меньше нуля: без него nz = 0. */
const short = (balance: number, nz: number) => balance < nz;

/**
 * «Самый низкий остаток — март, 9 000: ниже НЗ.» и что в нём: самое крупное разовое — оно и роняет месяц; разового
 * нет — самое крупное из повторов. Прогноз обычных трат «что в нём» не называет.
 */
export function lowestPhrase(months: Point[], nz: number, current: string): Phrase | null {
    if (months.length === 0) return null;
    const low = months.reduce((a, p) => (p.balance < a.balance ? p : a));
    // Ровный остаток и не ниже подушки — назвать нечего: «самый низкий — январь, 0» у человека без плана.
    if (!short(low.balance, nz) && months.every(p => p.balance === low.balance)) return null;
    const why = low.balance < 0 ? ': ниже нуля.' : low.balance < nz ? ': ниже НЗ.' : '.';
    const items = planned(low).sort((a, b) => b.amount - a.amount);
    const top = items.find(i => !i.isRecurring) ?? items[0];
    return {
        lead: `Самый низкий остаток — ${monthWord(low.yearMonth, current)}, ${fmtNum(round(low.balance))}${why}`,
        rest: top ? `В ${monthWord(low.yearMonth, current, 'prep')} — ${top.category} ${fmtNum(round(top.amount))}.` : null,
        sand: short(low.balance, nz),
    };
}

/** Строка разбивки бэка для взносов в цели (BaselineTimelineBuilder.CONTRIBUTIONS_LINE): взносы — не покупка. */
const CONTRIBUTIONS = 'Взносы в копилки';

/**
 * «Отпуск в июле — 64 000.» — самая крупная разовая трата горизонта: без повтора, без прогноза, не взносы. Крупная —
 * не меньше четверти средней траты месяца.
 * ponytail: четверть — на глаз; если фраза будет звать крупным мелкое или молчать о крупном — порог править здесь.
 */
export function bigPhrase(months: Point[], current: string): Phrase | null {
    if (months.length === 0) return null;
    const floor = months.reduce((s, p) => s + p.expense, 0) / months.length / 4;
    let best: { p: Point; name: string; amount: number } | null = null;
    for (const p of months) {
        for (const i of planned(p)) {
            if (i.isRecurring || i.category === CONTRIBUTIONS || i.amount < floor) continue;
            if (!best || i.amount > best.amount) best = { p, name: i.category, amount: i.amount };
        }
    }
    if (!best) return null;
    const when = monthWord(best.p.yearMonth, current, 'prep');
    return {
        lead: `${best.name} в ${when} — ${fmtNum(round(best.amount))}.`,
        rest: `В ${when} на картах ${fmtNum(round(best.p.balance))}.`,
    };
}

// ── «Только план» и порог (п. 22) ──────────────────────────────────────────

/** Прогноз обычных трат есть, если хоть один месяц расходится с остатком по планам. Нет — «Пока считаю только по плану». */
export function hasForecast(points: Point[]): boolean {
    return points.some(p => p.phase !== 'PAST' && p.balanceConfirmed != null && p.balanceConfirmed !== p.balance);
}

/**
 * «Только план, без обычных трат»: остаток — по планам (`balanceConfirmed`), разброса нет, прогноз уходит из разбивки
 * и из «уйдёт». Будущий капитал бэк ведёт за остатком с прогнозом (#277) — без прогноза он выше на ту же разницу;
 * текущий — с «Денег», как пришёл.
 */
export function planOnly(p: Point): Point {
    if (p.balanceConfirmed == null) return p;   // прошлый месяц: плана у него нет
    const items = p.breakdown?.expenseItems ?? [];
    const predicted = items.filter(i => i.isPredicted).reduce((s, i) => s + i.amount, 0);
    return {
        ...p,
        capital: p.phase === 'FUTURE' ? p.capital + p.balanceConfirmed - p.balance : p.capital,
        balance: p.balanceConfirmed,
        balanceLow: null,
        balanceHigh: null,
        expense: p.expense - predicted,
        nettoFlow: p.income - (p.expense - predicted),
        breakdown: p.breakdown && { ...p.breakdown, expenseItems: items.filter(i => !i.isPredicted) },
    };
}

/** «Капитал не ниже»: месяц ниже порога — песком; ровно на пороге — не ниже; порога нет — ничего. */
export function belowThreshold(capital: number, threshold: number | null): boolean {
    return threshold != null && capital < threshold;
}

/** Ниже НЗ или нуля — столбик песком. */
export const belowReserve = short;

// ── лист месяца (п. 21) ─────────────────────────────────────────────────────

export interface SheetLine { name: string; amount: string; sub: string | null; repeat: boolean }

export interface MonthSheet {
    title: string;
    cards: string;
    /** «ниже НЗ — 20 000. Разброс прогноза: 2 000 – 16 000.» — что есть из двух. */
    note: string | null;
    sand: boolean;
    income: { total: string; items: SheetLine[] };
    expense: { total: string; items: SheetLine[] };
    capital: { total: string; have: string; owe: string };
    journal: { to: string; label: string };
}

const line = (i: { category: string; amount: number; isRecurring: boolean; isPredicted: boolean }): SheetLine => ({
    name: i.category,
    amount: `${i.isPredicted ? '~' : ''}${fmtNum(round(i.amount))}`,
    sub: i.isPredicted ? 'прогноз' : null,
    repeat: i.isRecurring,
});

/**
 * Лист месяца (S6-YM, бывшая подсказка месяца): на картах на конец и разброс; придёт и уйдёт по категориям, повтор
 * значком, прогноз — «~» и словом; капитал — есть и должен. «Есть» — деньги и имущество: у бэка `assets` — только
 * имущество, капитал = есть − должен. Журнал открывается на 1-е число месяца.
 */
export function monthSheet(p: Point, nz: number, current: string, fan: boolean): MonthSheet {
    const notes: string[] = [];
    if (short(p.balance, nz)) notes.push(p.balance < 0 ? 'ниже нуля.' : `ниже НЗ — ${fmtNum(round(nz))}.`);
    if (fan && p.balanceLow != null && p.balanceHigh != null && p.balanceLow !== p.balanceHigh) {
        notes.push(`Разброс прогноза: ${fmtNum(round(p.balanceLow))} – ${fmtNum(round(p.balanceHigh))}.`);
    }
    return {
        title: monthTitle(p.yearMonth),
        cards: fmtNum(round(p.balance)),
        note: notes.length ? notes.join(' ') : null,
        sand: short(p.balance, nz),
        income: { total: fmtNum(round(p.income)), items: (p.breakdown?.incomeItems ?? []).map(line) },
        expense: { total: fmtNum(round(p.expense)), items: (p.breakdown?.expenseItems ?? []).map(line) },
        capital: { total: fmtNum(round(p.capital)), have: fmtNum(round(p.capital + p.liabilities)), owe: fmtNum(round(p.liabilities)) },
        journal: { to: `/budget?date=${p.yearMonth}-01`, label: `Открыть журнал ${monthWord(p.yearMonth, current, 'gen')}` },
    };
}

// ── примеренное (п. 20) ─────────────────────────────────────────────────────

/** Тело `POST /wishlist/simulation/recompute`: дельта примеренного по месяцам, как у пересчёта «Что с капиталом». */
export interface RecomputeBody { kind: WishlistKind; amount: number; targetDate: string; rate?: number; termMonths?: number }
export interface TriedEntry { name: string; body: RecomputeBody }

/**
 * Что примерено на «Примерить покупку» — тот же черновик (`sandboxStorage`). Примеряется только обсуждаемое: решённое и
 * сконвертированное уже в плане и в шкале, отложенное вне плана. Строка без даты не примеряется — как на примерке.
 * Дата до конца текущего месяца — на 1-е следующего: бэк считает дельту с месяца после текущего, а точка «сейчас» —
 * конец этого месяца. Кредит без своих ставки и срока в черновике — с хотелкиными.
 *
 * @param today сегодня по календарю бэка
 */
export function triedEntries(
    draft: SandboxState,
    items: Pick<WishlistItem, 'id' | 'kind' | 'name' | 'status' | 'convertedTo' | 'rate' | 'termMonths'>[],
    today: string,
): TriedEntry[] {
    // ponytail: покупка в этом месяце ляжет на 1-е следующего — точнее месяца шкала не показывает.
    const nextMonth = tryOnDate(today, today);
    const when = (date: string) => (date >= nextMonth ? date : nextMonth);
    const out: TriedEntry[] = [];
    for (const t of draft.enabled) {
        const item = t.ref && items.find(i => i.id === t.ref!.id);
        if (!item || !t.date || item.status !== 'OPEN' || item.convertedTo) continue;
        // Способ из «Решить» (срез 6, п. 13): «Частями» — кредит, «Копить» — копилка, «Разом» — трата, какой бы ни была
        // хотелка; черновик без способа — по виду хотелки.
        const kind: WishlistKind = t.creditRate != null ? 'CREDIT' : (t.stretchMonths ?? 0) >= 1 ? 'SAVINGS'
            : item.kind === 'CREDIT' ? 'CREDIT' : 'WISHLIST';
        const body: RecomputeBody = { kind, amount: t.amount, targetDate: when(t.date) };
        const rate = t.creditRate ?? item.rate, term = t.creditTermMonths ?? item.termMonths;
        if (kind === 'CREDIT' && rate != null) body.rate = rate;
        if (kind === 'CREDIT' && term != null) body.termMonths = term;
        out.push({ name: item.name, body });
    }
    for (const t of draft.adhoc) {
        if (t.date) out.push({ name: `а если ${fmtNum(t.amount)}`, body: { kind: 'WISHLIST', amount: t.amount, targetDate: when(t.date) } });
    }
    return out;
}

/** «с примеркой «Телефон»», несколько — «… и ещё 2». */
export function triedLabel(names: string[]): string {
    return `с примеркой «${names[0]}»${names.length > 1 ? ` и ещё ${names.length - 1}` : ''}`;
}

/** Капитал с примеренным по будущим месяцам: дельта копится с месяца покупки. Нет примеренного — нет пунктира. */
export function triedCapital(months: Point[], deltas: MonthDelta[][]): number[] | null {
    if (deltas.length === 0 || months.length === 0) return null;
    return composeTimeline(months.map(p => ({ account: p.balance, capital: p.capital })),
        deltas.map(delta => ({ active: true, delta }))).map(p => p.capital);
}

