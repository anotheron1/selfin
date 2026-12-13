import type { PocketResponse, SandboxDayDelta, SandboxTryOn, TargetFund, WishlistItem } from '../types/api';
import { fmtDayShort, fmtDayYear, fmtNum } from './format';
import { ruPlural } from './plural';
import { tryOnDate } from './sandboxMath';

/**
 * Счёт листа «Решить» (срез 6, п. 13; доски S6-PD2, S6-PD2B, S6-PD3) — на фронте, из ответа примерки: зоны ползунков,
 * строки под ними, итог, аннуитет «Частями». Правило «Свободно» — то же, что у движка (`PocketEngine`): самый низкий
 * остаток до конца срока минус НЗ; хвост траектории после срока — для графика, в число не входит.
 *
 * Остаток строки масштабируется линейно: у «Разом», «Копить» и «Частями» дельта по дням пропорциональна сумме, поэтому
 * ползунок суммы двигает график сразу, а ответ бэка лишь уточняет его (ANO-111).
 */

export type Way = 'ONCE' | 'SAVE' | 'PARTS';

/** Дата ± дни, без UTC-сдвига местного часового пояса. */
export function addDays(iso: string, n: number): string {
    const [y, m, d] = iso.split('-').map(Number);
    return new Date(Date.UTC(y, m - 1, d + n)).toISOString().slice(0, 10);
}

/** Накопленная дельта строки к каждому дню траектории (расход — минус). */
export function cumOn(dates: string[], days: SandboxDayDelta[]): number[] {
    const sorted = [...days].sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
    let j = 0;
    let run = 0;
    return dates.map(d => {
        while (j < sorted.length && sorted[j].date <= d) run += Number(sorted[j++].delta);
        return run;
    });
}

/** «Разом»: вся сумма уходит в день покупки. */
export const onceCum = (dates: string[], amount: number, date: string): number[] => dates.map(d => (d >= date ? -amount : 0));

export const without = (balances: number[], cum: number[]): number[] => balances.map((b, i) => b - cum[i]);
export const plus = (balances: number[], cum: number[]): number[] => balances.map((b, i) => b + cum[i]);

export interface DecideInput {
    /** Дни траектории примерки, с хвостом после срока. */
    dates: string[];
    /** Остаток со всем примеренным, кроме этой хотелки. */
    rest: number[];
    /** Дельта хотелки на 1 ₽ суммы — при нынешних способе и дате. */
    unit: number[];
    /** Конец срока: «Свободно» считается до него. */
    end: string;
    /** НЗ, который держит «Свободно». */
    buffer: number;
    amount: number;
    /** Дата покупки «Разом» — для зоны «Когда»; у «Копить» и «Частями» — null (спека, «Решения, которых нет на досках»). */
    date: string | null;
    tomorrow: string;
}

export interface DecideView {
    /** Остаток по дням с хотелкой — график. */
    balances: number[];
    /** «Свободно» до конца срока с хотелкой; минус — не хватит. */
    free: number;
    /** День самого низкого остатка. */
    minDate: string;
    fits: boolean;
    /** Наибольшая сумма, что влезает; null — в срок не попадает, любая влезает. */
    max: number | null;
    /** «Разом»: первый день, с которого эта сумма влезает; не влезает до конца срока — день после него. */
    firstDay: string | null;
}

export function decide(i: DecideInput): DecideView {
    const balances = i.rest.map((b, k) => b + i.amount * i.unit[k]);
    let min = Infinity;
    let minDate = i.dates[0];
    let max = Infinity;
    let restGap = false;
    i.dates.forEach((d, k) => {
        if (d > i.end) return;
        if (balances[k] < min) { min = balances[k]; minDate = d; }
        const room = i.rest[k] - i.buffer;
        if (i.unit[k] < 0) max = Math.min(max, room / -i.unit[k]);
        else if (room < 0) restGap = true;
    });
    const fitMax = restGap ? 0 : max === Infinity ? null : Math.max(0, Math.floor(max + 1e-6));
    const free = min === Infinity ? 0 : Math.round((min - i.buffer) * 100) / 100;
    return {
        balances, free, minDate,
        fits: free >= 0,
        max: fitMax,
        firstDay: i.date == null ? null : firstFit(i, restGap),
    };
}

/** Первый день с завтра до конца срока, когда покупка разом не уводит «Свободно» ниже нуля. */
function firstFit(i: DecideInput, restGap: boolean): string {
    const after = addDays(i.end, 1);
    if (restGap) return after;
    // Самый низкий остаток от дня до конца срока: с этого дня покупка его и уменьшает.
    const inside = i.dates.map((d, k) => [d, i.rest[k]] as const).filter(([d]) => d <= i.end);
    let suffix = Infinity;
    let first: string | null = null;
    for (let k = inside.length - 1; k >= 0; k--) {
        suffix = Math.min(suffix, inside[k][1]);
        if (inside[k][0] < i.tomorrow) break;
        if (suffix - i.buffer >= i.amount - 1e-6) first = inside[k][0];
        else break;   // раньше — ещё ниже: самый низкий от более раннего дня не выше
    }
    return first ?? (after > i.tomorrow ? after : i.tomorrow);
}

/** Предел «Сколько» (п. 13): вдвое от суммы хотелки; без суммы — вдвое от «Свободно» до конца срока. */
export function amountLimit(itemAmount: number | null, free: number): { limit: number; why: string } {
    if (itemAmount != null && itemAmount > 0) return { limit: 2 * itemAmount, why: 'вдвое от суммы' };
    return { limit: Math.max(0, Math.round(2 * free)), why: 'вдвое от «Свободно»' };
}

const day = fmtDayShort;
/** Точка в конце фразы — одна, даже если фраза кончается датой «10 янв.». */
export const stop = (s: string): string => s.replace(/\.?$/, '.');

/** Строка под «Сколько» — про место ползунка (п. 13). */
export function amountText(v: DecideView, amount: number, end: string, lim: { limit: number; why: string }): string {
    if (v.fits) {
        const more = v.max != null ? ` Больше ${fmtNum(v.max)} — уже не хватит.` : '';
        const knob = lim.limit > 0 ? ` Ползунок — до ${fmtNum(lim.limit)}, ${lim.why}; точно — нажми на число.` : ' Точно — нажми на число.';
        return `${fmtNum(amount)} влезает: до ${day(end)} останется ${fmtNum(v.free)}.${more}${knob}`;
    }
    const upTo = v.max != null && v.max > 0 ? `Влезает до ${fmtNum(v.max)}` : 'Меньшая сумма тоже не влезает';
    const later = v.firstDay ? ` — или позже, с ${day(v.firstDay)}` : '';
    return stop(`${fmtNum(amount)} не влезает: ${day(v.minDate)} не хватит ${fmtNum(-v.free)}. ${upTo}${later}`);
}

/**
 * «после зарплаты» (S6-PD): день ближайшего дохода — тот же, что срок «До дохода» на «Сегодня» (`GET /pocket` без срока,
 * `PocketInputAssembler`). Дохода в плане впереди нет — срок условный (`fallback`): дня нет, чипа нет, ответ без
 * требований (правило 5).
 */
export function paydayOf(p: Pick<PocketResponse, 'horizon'>, tomorrow: string): string | null {
    const h = p.horizon;
    return h.type === 'NEXT_INCOME' && !h.fallback && h.endDate >= tomorrow ? h.endDate : null;
}

export type WhenChip = 'NOW' | 'PAYDAY' | 'DATE' | '';

/** Чипы «Когда» — запасной ввод даты рядом с ползунком (S6-PD): «сейчас» — завтра, «после зарплаты», «дата» — ввод даты. */
export const whenOptions = (payday: string | null) => [
    { value: 'NOW', label: 'сейчас' },
    ...(payday ? [{ value: 'PAYDAY', label: `после зарплаты, ${day(payday)}` }] : []),
    { value: 'DATE', label: 'дата' },
];

/**
 * Выбранный чип — по дате листа, той же, что у ползунка. «дата» — пока открыт ввод даты; иначе — какой из быстрых
 * ответов совпал с датой. День с ползунка мимо них — ни один чип не выбран; пустая дата — тоже.
 */
export function whenChip(date: string, tomorrow: string, payday: string | null, exact: boolean): WhenChip {
    if (exact) return 'DATE';
    if (date === payday) return 'PAYDAY';
    return date === tomorrow ? 'NOW' : '';
}

/**
 * Набранное в поле «Когда» — день листа: в сроке ползунка или тот, что на листе уже стоит (хотелка с далёким сроком его
 * приносит сама).
 */
export const dateFits = (d: string, date: string, tomorrow: string, last: string): boolean =>
    d === date || (d >= tomorrow && d <= last);

/** Дата набрана целиком. Chrome на компьютере шлёт год по цифре: «0202-01-15» — ещё не дата. */
export const dateFull = (d: string): boolean => /^[1-9]\d{3,}-/.test(d);

/** Пределы «Когда» рядом с полем — о сроке, не о человеке (правило 12): «с 11 дек. по 11 июн. 2027». */
export const whenLimits = (today: string, tomorrow: string, last: string): string =>
    `с ${fmtDayYear(tomorrow, today)} по ${fmtDayYear(last, today)}`;

/** Строка под «Когда» (п. 13): только у «Разом». */
export function whenText(v: DecideView, date: string, amount: number, end: string, tomorrow: string, last: string): string {
    if (date > end) return `${day(date)} — позже ${day(end)}: «Свободно» до ${day(end)} не меняет. Дальше — срок «До покупки».`;
    if (!v.fits) {
        return stop(`${day(date)} не влезает: ${day(v.minDate)} не хватит ${fmtNum(-v.free)}. С ${fmtNum(amount)} — влезает с ${day(v.firstDay ?? addDays(end, 1))}`);
    }
    const earlier = v.firstDay && v.firstDay > tomorrow ? ` Раньше ${day(v.firstDay)} не хватит.` : '';
    return stop(`${day(date)} — влезает.${earlier} Ползунок — до ${day(last)}`);
}

/** Итог строкой (п. 13): «Свободно» до конца срока — было → станет. */
export function totalText(was: number, v: DecideView, end: string): string {
    const head = `«Свободно» до ${day(end)}: ${fmtNum(was)} → ${fmtNum(v.free)}`;
    return v.fits ? head : stop(`${head}. Не хватит ${day(v.minDate)}`);
}

/**
 * Платёж «Частями» по аннуитету (п. 15) — та же формула, что у бэка (`SandboxLayout.monthlyPmt`); ставка 0 — сумма на
 * срок. На экране — в рублях: график банка всё равно может разойтись на рубли (правило 3).
 */
export function annuity(amount: number, ratePct: number, months: number): { monthly: number; overpay: number; total: number } {
    const r = ratePct / 100 / 12;
    const pmt = r === 0 ? amount / months : (amount * r * (1 + r) ** months) / ((1 + r) ** months - 1);
    const total = pmt * months;
    return { monthly: Math.round(pmt), overpay: Math.round(total - amount), total: Math.round(total) };
}

/** «Копить» n месяцев: конец месяца последнего взноса — как бэк (`SandboxLayout.stretchTargetDate`). */
export function saveDate(today: string, months: number): string {
    const [y, m] = today.split('-').map(Number);
    return new Date(Date.UTC(y, m + Math.max(1, months), 0)).toISOString().slice(0, 10);
}

/**
 * Строка черновика — в запрос примерки. «Копить» n месяцев: дата не раньше месяца n-го взноса от сегодня — черновик из
 * прошлого месяца иначе бэк отвергнет (`maxStretchMonths`), и сбросится вся примерка. Прочее — прошедшая дата на 1-е.
 */
export function requestTry(t: SandboxTryOn, today: string): SandboxTryOn {
    const n = t.stretchMonths ?? 0;
    if (n < 1) return { ...t, date: tryOnDate(t.date, today) };
    const fresh = saveDate(today, n);
    return t.date.slice(0, 7) >= fresh.slice(0, 7) ? t : { ...t, date: fresh };
}

/** «по 10 000 в месяц, 3 взноса — купишь к 28 февр.» (п. 14). */
export function saveText(amount: number, months: number, today: string): string {
    const n = Math.max(1, months);
    const per = Math.round((amount / n) * 100) / 100;
    return `по ${fmtNum(per)} в месяц, ${n} ${ruPlural(n, ['взнос', 'взноса', 'взносов'])} — купишь к ${day(saveDate(today, n))}`;
}

/** Первый платёж «Частями» — через месяц, в число покупки; короче месяц — в последний день (`SandboxLayout.layoutCredit`). */
export function nextMonthDay(date: string): string {
    const [y, m, d] = date.split('-').map(Number);
    const lastDay = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
    return new Date(Date.UTC(y, m, Math.min(d, lastDay))).toISOString().slice(0, 10);
}

/**
 * Способ по умолчанию. Примеренная — из черновика, как его читает бэк (`PocketSandboxService`: кредит — есть ставка
 * или срок, «Копить» — растяжка от месяца): выбранное в «Решить» не теряется у кредита и копилки. Иначе — по виду.
 */
export function defaultWay(item: { kind: string; stretchMonthsDefault: number | null }, p: SandboxTryOn | null): Way {
    if (p) return p.creditRate != null || p.creditTermMonths != null ? 'PARTS' : (p.stretchMonths ?? 0) >= 1 ? 'SAVE' : 'ONCE';
    if (item.kind === 'CREDIT') return 'PARTS';
    if ((item.stretchMonthsDefault ?? 0) >= 1 || item.kind === 'SAVINGS') return 'SAVE';
    return 'ONCE';
}

/**
 * Строка хотелки в списке (п. 12; S6-PA): когда и способ — «26 нояб. · разом», «к 31 мая · копить по 7 000 в месяц»,
 * «срок не задан». Прошедшая дата у примеренной — о дате, не о человеке (ANO-236, правило 12).
 */
export function wishLine(item: { kind: string; amount: number | null; date: string | null; stretchMonthsDefault: number | null; creditRate: number | null; creditTermMonths: number | null },
    p: SandboxTryOn | null, today: string): string {
    const way = defaultWay(item, p);
    const amount = p?.amount ?? item.amount ?? 0;
    if (way === 'SAVE') {
        const n = p?.stretchMonths ?? item.stretchMonthsDefault ?? 0;
        if (n >= 1) return `к ${day(saveDate(today, n))} · копить по ${fmtNum(Math.round((amount / n) * 100) / 100)} в месяц`;
    }
    const date = p?.date || item.date;
    if (!date) return way === 'SAVE' ? 'копить · срок не задан' : 'срок не задан';
    if (p && date <= today) return `${date === today ? 'дата сегодня' : 'дата прошла'} — примеряю на ${day(tryOnDate(date, today))}`;
    if (way === 'PARTS') {
        const term = p?.creditTermMonths ?? item.creditTermMonths ?? 12;
        return `${day(date)} · частями, ${term} × ${fmtNum(annuity(amount, p?.creditRate ?? item.creditRate ?? 0, term).monthly)}`;
    }
    return `${day(date)} · ${way === 'SAVE' ? 'копить' : 'разом'}`;
}

/**
 * Строка решённой (п. 12; S6-PA): «в плане · 30 нояб., бронь», «частями, 12 × 2 750», «копить · цель на «Целях»».
 *
 * @param fund цель или кредит, созданные из хотелки, — из них вид решения; null — хотелка решена сама
 */
export function decidedLine(w: Pick<WishlistItem, 'kind' | 'amount' | 'targetDate' | 'rate' | 'termMonths' | 'monthlyPMT'>,
    fund: Pick<TargetFund, 'purchaseType' | 'targetAmount' | 'targetDate' | 'creditRate' | 'creditTermMonths'> | null): string {
    const parts = (amount: number, rate: number | null | undefined, term: number | null | undefined, pmt?: number | null) =>
        term ? `частями, ${term} × ${fmtNum(Math.round(pmt ?? annuity(amount, rate ?? 0, term).monthly))}` : 'частями';
    if (fund) {
        if (fund.purchaseType === 'CREDIT') return parts(Number(fund.targetAmount ?? w.amount), fund.creditRate, fund.creditTermMonths);
        return `копить · цель на «Целях»${fund.targetDate ? `, к ${day(fund.targetDate)}` : ''}`;
    }
    if (w.kind === 'CREDIT') return parts(w.amount, w.rate, w.termMonths, w.monthlyPMT);
    if (w.kind === 'SAVINGS') return w.targetDate ? `копить · к ${day(w.targetDate)}` : 'копить · без срока';
    return w.targetDate ? `в плане · ${day(w.targetDate)}, бронь` : 'в плане';
}
