import type { FinancialEvent } from '../types/api';
import { PRIORITY_DOT_CONFIG } from './priority';
import { byRecencyDesc, compareByRecency } from './eventOrder';
import { fmtDayShort } from './format';
import { transferComment } from './eventCard';
import { ruPlural } from './plural';

/**
 * Журнал на два списка (ANO-176): что идёт в дни, а что — в ожидания месяца (кружки, лист, сетка недель).
 *
 * Это правило, а не вид. На дизайн-сессии журнал будут перерисовывать — раскладка уйдёт,
 * правило останется, поэтому оно живёт здесь, а не в разметке страницы.
 *
 * Спека: docs/superpowers/specs/2026-09-24-journal-two-lists-design.md
 */

/** Плановая строка-ожидание: сумма примерная, тратится по ходу. Правило по характеру, а не по типу. */
export const isExpectationPlan = (e: FinancialEvent): boolean =>
    e.eventKind === 'PLAN' && e.priority === 'MEDIUM';

/** Основной список: брони, хотелки и все факты — факт всегда точен, в том числе факт ожидания. */
export const mainListEvents = (events: FinancialEvent[]): FinancialEvent[] =>
    events.filter((e) => !isExpectationPlan(e));

const DOW = ['вс', 'пн', 'вт', 'ср', 'чт', 'пт', 'сб'];

/** «пн 7». ISO-дата разбирается руками: new Date('yyyy-mm-dd') читает её как UTC и вечером сдвигает день. */
export function dayLabel(iso: string): string {
    const [y, m, d] = iso.split('-').map(Number);
    return `${DOW[new Date(y, m - 1, d).getDay()]} ${d}`;
}

/**
 * `?date=` журнала — «Открыть день в журнале» с листа дня (срез 2, п. 8): месяц и год из даты, прокрутка к дню.
 * Не дата или несуществующий день — null: журнал открывается как обычно, на текущем месяце.
 */
export function journalDate(param: string | null): { iso: string; year: number; month: number } | null {
    if (!param || !/^\d{4}-\d{2}-\d{2}$/.test(param)) return null;
    const [y, m, d] = param.split('-').map(Number);
    const dt = new Date(y, m - 1, d);
    if (dt.getFullYear() !== y || dt.getMonth() !== m - 1 || dt.getDate() !== d) return null;
    return { iso: param, year: y, month: m - 1 };
}

// ── Журнал по дням (срез 3, п. 6; доски Zh2-J8, Zh2-J8b, S3-F7) ───────────────────────────────────────

/** Строка журнала — что нарисовать; вид — у страницы. */
export interface JournalRow {
    event: FinancialEvent;
    /** Запись — кружок залит; план — контур. */
    fact: boolean;
    kind: 'bron' | 'ozh' | 'hot';
    name: string;
    /** «Продукты · к ожиданию», «сегодня · бронь · оплачено 10 000». */
    sub: string;
    /** У плана — остаток: оплаченное несут его записи. */
    amount: number | null;
    income: boolean;
    /** План-хотелка приглушён (Zh2-J8b). */
    muted: boolean;
    /** Пара для подсветки наведением: план и его записи (ANO-42). */
    group: string;
}

export interface JournalDay { iso: string; title: string; plans: JournalRow[]; records: JournalRow[] }

export interface JournalWeek {
    label: string;
    start: string;
    end: string;
    /** Неделя с сегодня — без заголовка, всегда открыта. */
    current: boolean;
    /** Открыта сразу: текущая, а в месяце без неё — свежая. */
    open: boolean;
    count: number;
    days: JournalDay[];
}

export interface JournalAhead {
    title: string;
    count: number;
    /** «Связь 15-го, Зарплата 25-го» — строка свёрнутого списка. */
    summary: string;
    groups: { label: string; rows: JournalRow[] }[];
    /** Все даты месяца: лента остаётся навигацией и в пустой день. */
    days: { iso: string; label: string; rows: JournalRow[] }[];
    /** Сегодня в текущем месяце, иначе ближайшая к сегодня граница месяца. */
    initialDate: string;
    /** Точка «Сегодня» есть только в текущем месяце. */
    todayDate: string | null;
}

export interface JournalView { ahead: JournalAhead | null; weeks: JournalWeek[] }

const KIND = { HIGH: 'bron', MEDIUM: 'ozh', LOW: 'hot' } as const;
const IN_MONTH = ['январе', 'феврале', 'марте', 'апреле', 'мае', 'июне', 'июле', 'августе', 'сентябре', 'октябре', 'ноябре', 'декабре'];
const rub = (n: number) => Math.round(n).toLocaleString('ru-RU').replace(/\s/g, '\u00a0');
const iso = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const parse = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d); };
const shift = (s: string, days: number) => { const d = parse(s); d.setDate(d.getDate() + days); return iso(d); };
const dow = (s: string) => DOW[parse(s).getDay()];
const cap = (s: string) => s[0].toUpperCase() + s.slice(1);

/** «сегодня», «вчера», «15 нояб., вс». */
function dateWord(date: string, today: string): string {
    if (date === today) return 'сегодня';
    if (date === shift(today, -1)) return 'вчера';
    return `${fmtDayShort(date)}, ${dow(date)}`;
}

/** Недели месяца с понедельника, обрезанные краями месяца. */
function monthWeeks(year: number, month: number): { start: string; end: string }[] {
    const first = iso(new Date(year, month, 1));
    const last = iso(new Date(year, month + 1, 0));
    const weeks = [];
    let monday = shift(first, -((parse(first).getDay() + 6) % 7));
    while (monday <= last) {
        const sunday = shift(monday, 6);
        weeks.push({ start: monday < first ? first : monday, end: sunday > last ? last : sunday });
        monday = shift(monday, 7);
    }
    return weeks;
}

/** «2–8 нояб.», «1 нояб.». */
const weekLabel = (w: { start: string; end: string }) =>
    w.start === w.end ? fmtDayShort(w.end) : `${parse(w.start).getDate()}–${fmtDayShort(w.end)}`;

const remainderOf = (p: FinancialEvent) => (p.plannedAmount ?? 0) - (p.linkedFactsAmount ?? 0);

/** План закрыт записями — его несут они; план не рисуется. */
const settledByFacts = (p: FinancialEvent) => p.linkedFactsCount > 0 && remainderOf(p) <= 0;
/** План закрыт старым путём, суммой в самом плане (ANO-25), — записей нет, он сам стоит записью. */
const settledInPlace = (p: FinancialEvent) =>
    p.linkedFactsCount === 0 && (p.status === 'EXECUTED' || p.factAmount != null);

/** Связь записи с планом словами: «к ожиданию», «по брони», «часть брони», «к хотелке». */
function linkWord(f: FinancialEvent, byId: Map<string, FinancialEvent>): string | null {
    if (!f.parentEventId) return null;
    const plan = byId.get(f.parentEventId);
    if (!plan) return f.parentPlanDescription ? `к плану «${f.parentPlanDescription}»` : null;
    if (plan.priority === 'MEDIUM') return 'к ожиданию';
    if (plan.priority === 'LOW') return 'к хотелке';
    return plan.linkedFactsCount === 1 && remainderOf(plan) <= 0 ? 'по брони' : 'часть брони';
}

const nameOf = (e: FinancialEvent) =>
    e.type === 'FUND_TRANSFER' ? (e.targetFundName ?? 'Копилка') : (e.description || e.categoryName);

/** Перевод с минусом — снятие из копилки (TargetFundService.transferToPocket), а не накопление в неё. */
const fundWay = (amount: number | null) => ((amount ?? 0) < 0 ? 'из копилки' : 'в копилку');

function recordRow(e: FinancialEvent, byId: Map<string, FinancialEvent>): JournalRow {
    const sub = e.type === 'FUND_TRANSFER'
        ? ['Накопление', fundWay(e.factAmount ?? e.plannedAmount), transferComment(e) || null].filter(Boolean).join(' · ')
        : [e.description ? e.categoryName : null, e.eventKind === 'FACT' ? linkWord(e, byId) : null,
            // Срез 4, п. 18 (S4-K2), решение 72: «Жильё и быт · частями».
            e.onCredit ? 'частями' : null].filter(Boolean).join(' · ');
    return {
        event: e, fact: true, kind: KIND[e.priority], name: nameOf(e), sub,
        amount: e.factAmount ?? e.plannedAmount, income: e.type === 'INCOME', muted: false,
        group: e.parentEventId ?? e.id,
    };
}

function planRow(e: FinancialEvent, today: string): JournalRow {
    const income = e.type === 'INCOME';
    const paid = e.linkedFactsAmount ?? 0;
    // В дне дата уже в заголовке: у плана — только «сегодня» и «вчера», как на доске; иначе на 390 за край уходит
    // «оплачено 3 000». Во «Впереди» дата нужна.
    const word = dateWord(e.date!, today);
    const sub = [
        e.date! > today || e.date === today || e.date === shift(today, -1) ? word : null,
        e.type === 'FUND_TRANSFER' ? fundWay(e.plannedAmount) : PRIORITY_DOT_CONFIG[e.priority].name.toLowerCase(),
        e.type === 'FUND_TRANSFER' ? (transferComment(e) || null) : null,
        paid > 0 ? `${income ? 'получено' : 'оплачено'} ${rub(paid)}` : null,
    ].filter(Boolean).join(' · ');
    return {
        event: e, fact: false, kind: KIND[e.priority], name: nameOf(e), sub,
        amount: e.plannedAmount == null ? null : remainderOf(e), income, muted: e.priority === 'LOW', group: e.id,
    };
}

/**
 * Журнал месяца по дням (срез 3, п. 6): будущее — свёрнутым «Впереди»; прошлое и сегодня — неделями, свежая первой,
 * в дне план блоком «по плану» над записями. Ожидания — не здесь: у них свой блок.
 */
export function journalView(
    events: FinancialEvent[], year: number, month: number, today: string, before: FinancialEvent[] = [],
): JournalView {
    // Планы из «хвоста» прошлого месяца (beforeMonth) нужны только для подписи связи («к ожиданию»)
    // у записей начала месяца, привязанных к границе — сами планы прошлого месяца в список дней не попадают.
    const byId = new Map([...before, ...events].filter((e) => e.eventKind === 'PLAN').map((e) => [e.id, e] as const));
    const rows = mainListEvents(events)
        .filter((e) => e.date != null && !(e.eventKind === 'PLAN' && settledByFacts(e)))
        .map((e) => (e.eventKind === 'FACT' || settledInPlace(e) ? recordRow(e, byId) : planRow(e, today)));

    const weeks = monthWeeks(year, month);
    const weekOf = (date: string) => weeks.find((w) => w.start <= date && date <= w.end)!;

    const overdue = rows.filter((r) => !r.fact && r.event.priority === 'HIGH' && r.event.status === 'PLANNED'
        && r.event.date! <= today && (r.amount ?? 0) > 0);
    const future = rows.filter((r) => r.event.date! > today
        && (r.event.eventKind === 'FACT' || r.event.status === 'PLANNED'))
        .sort((a, b) => compareByRecency(a.event, b.event));
    const timeline = [...overdue, ...future].sort((a, b) => compareByRecency(a.event, b.event));
    const groups: JournalAhead['groups'] = [];
    for (const r of future) {
        const w = weekOf(r.event.date!);
        const label = w.start <= today ? `Эта неделя, ${weekLabel(w)}` : weekLabel(w);
        if (groups.at(-1)?.label !== label) groups.push({ label, rows: [] });
        groups.at(-1)!.rows.push(r);
    }
    const first = iso(new Date(year, month, 1));
    const last = iso(new Date(year, month + 1, 0));
    const initialDate = today < first ? first : today > last ? last : today;
    const days: JournalAhead['days'] = [];
    for (let date = first; date <= last; date = shift(date, 1)) {
        days.push({ iso: date, label: dayLabel(date), rows: timeline.filter((r) => r.event.date === date) });
    }
    const ahead = {
        title: `Брони и планы в ${IN_MONTH[month]}`,
        count: timeline.length,
        summary: timeline.length > 0
            ? timeline.map((r) => `${r.name} ${parse(r.event.date!).getDate()}-го`).join(', ')
            : 'В этом месяце строк нет',
        groups,
        days,
        initialDate,
        todayDate: first <= today && today <= last ? today : null,
    };

    const timelineIds = new Set(overdue.map((r) => r.event.id));
    const past = rows.filter((r) => r.event.date! <= today && !timelineIds.has(r.event.id));
    const shown = weeks.filter((w) => w.start <= today).reverse();
    const hasCurrent = shown.some((w) => w.end >= today);
    return {
        ahead,
        weeks: shown.map((w, i) => {
            const inWeek = past.filter((r) => w.start <= r.event.date! && r.event.date! <= w.end);
            const dates = [...new Set(inWeek.map((r) => r.event.date!))].sort().reverse();
            const current = w.end >= today;
            return {
                label: weekLabel(w), start: w.start, end: w.end, current, open: current || (!hasCurrent && i === 0), count: inWeek.length,
                days: dates.map((date) => {
                    const word = dateWord(date, today);
                    const title = date === today || date === shift(today, -1)
                        ? `${cap(word)}, ${fmtDayShort(date)}, ${dow(date)}`
                        : `${cap(dow(date))}, ${fmtDayShort(date)}`;
                    const ofDay = inWeek.filter((r) => r.event.date === date);
                    return {
                        iso: date, title,
                        plans: ofDay.filter((r) => !r.fact).sort((a, b) => compareByRecency(a.event, b.event)),
                        records: ofDay.filter((r) => r.fact).sort((a, b) => byRecencyDesc(a.event, b.event)),
                    };
                }),
            };
        }),
    };
}

// ── Ожидания месяца (срез 3, п. 10; доски Zh2-J8, S3-X1, S3-X4, S3-X5) ─────────────────────────────────

/** Запись к строке ожидания — строка листа: «Пятёрочка · сегодня 1 240 ₽». */
export interface ExpectationRecord { id: string; name: string; when: string; amount: number; event: FinancialEvent }

/** Неделя ожидания: строки, чья дата в этой неделе, и записи к ним. */
export interface ExpectationWeek {
    start: string;
    end: string;
    /** «Эта неделя, 9–15 нояб.», «16–22 нояб.», «2–8 нояб., прошла»; у разового — дата строки «20 нояб., пт». */
    label: string;
    /** «9–15 нояб.», у разового — «20 нояб., пт»: заголовок блока под сеткой. */
    range: string;
    current: boolean;
    /** Прошла — приглушена: прошедшее ожидание в число не входит. */
    past: boolean;
    lines: FinancialEvent[];
    planned: number;
    /** Сумма одной строки, если строк больше одной и суммы равны, — «7 × 500 ₽». */
    each: number | null;
    /**
     * Сколько записано к строкам недели (`linkedFactsAmount`). «Осталось», цвета и полосы нет — граница по запрету 1;
     * «записано» выбрал владелец (ANO-227 п. 3, решение 51).
     */
    recorded: number;
    records: ExpectationRecord[];
}

/** Ожидание одной категории (у перевода — копилки): кружок, лист и строка сетки. */
export interface ExpectationGroup {
    key: string;
    title: string;
    income: boolean;
    /** Форма «+» с категорией ожидания — кружок с «+» и «Записать». */
    preset: { type: FinancialEvent['type']; categoryId?: string; targetFundId?: string };
    /** Первая строка — значок кружка и «Изменить ожидание» без открытой недели. */
    first: FinancialEvent;
    total: number;
    /** Разовое — одна строка в месяце. */
    single: boolean;
    /** Подпись под кружком: «≈ 15 000 ₽», «8 000 ₽ · неделя». */
    caption: string;
    /** «ожидание · около 15 000 ₽ в ноябре», «… · каждый понедельник по 8 000 ₽», «… · 20 нояб., пт». */
    subtitle: string;
    weeks: ExpectationWeek[];
    /** Неделя, открытая в листе сразу: текущая, иначе ближайшая впереди, иначе последняя. */
    open: number;
    /** Заметки строк: «вс 29 — 2 000 ₽ «Закупка к празднику»». */
    notes: string[];
    /** Пояснение под листом — справка «Как устроен журнал» на месте (решение 8). */
    footnote: string;
}

export const EVERY = ['каждое воскресенье', 'каждый понедельник', 'каждый вторник', 'каждую среду', 'каждый четверг', 'каждую пятницу', 'каждую субботу'];

/**
 * Окно «своей недели» ожидания (ExpectationMatch.OWN_WEEK_DAYS_BACK = 6): фиксированные 7 дней
 * `[plan.date, plan.date + 6]` от одной даты плана, а не произвольный пользовательский диапазон `[start, end]`.
 * На границе месяца окно естественно задевает начало следующего, если `plan.date + 6 >= 1-е число`.
 */
export const OWN_WEEK_DAYS_BACK = 6;

const datedExpectations = (events: FinancialEvent[]) => events
    .filter((e) => isExpectationPlan(e) && e.date != null)
    .sort((a, b) => (a.date! < b.date! ? -1 : a.date! > b.date! ? 1 : a.createdAt < b.createdAt ? -1 : a.createdAt > b.createdAt ? 1 : a.id.localeCompare(b.id)));

const sumOf = (rows: FinancialEvent[]) => rows.reduce((s, e) => s + (e.plannedAmount ?? 0), 0);

/** Строки через 7 дней одной суммой — ожидание «неделей» (S3-X4). */
const isWeekly = (rows: FinancialEvent[]) => rows.length > 1
    && rows.every((e, i) => e.plannedAmount === rows[0].plannedAmount && (i === 0 || e.date === shift(rows[i - 1].date!, 7)));

/** Полные календарные недели (пн–вс), пересекающие месяц; не обрезаются краями месяца. */
function calendarWeeks(year: number, month: number): { start: string; end: string }[] {
    const first = iso(new Date(year, month, 1));
    const last = iso(new Date(year, month + 1, 0));
    const weeks = [];
    let monday = shift(first, -((parse(first).getDay() + 6) % 7));
    while (monday <= last) {
        weeks.push({ start: monday, end: shift(monday, 6) });
        monday = shift(monday, 7);
    }
    return weeks;
}

/** «9–15 нояб.» внутри одного месяца, «30 нояб. – 6 дек.» на границе двух месяцев. */
const rangeLabel = (start: string, end: string) =>
    start === end ? fmtDayShort(end)
        : start.slice(0, 7) === end.slice(0, 7) ? `${parse(start).getDate()}–${fmtDayShort(end)}`
            : `${fmtDayShort(start)} – ${fmtDayShort(end)}`;

/**
 * Дни после месяца, чьи записи могут встать к его строкам: правило «своей недели» (ExpectationMatch, шесть дней назад)
 * ставит запись 1–6 дек. к строке 30 нояб. Журнал читает их отдельно — только для ожиданий (ревью Codex на #233).
 */
export function afterMonth(year: number, month: number): { start: string; end: string } {
    const start = iso(new Date(year, month + 1, 1));
    return { start, end: shift(start, OWN_WEEK_DAYS_BACK - 1) };
}

/**
 * Дни до месяца, чьи планы ожидания пересекают его границу окном «своей недели» `[date, date + 6]`:
 * для декабря — 25–30 нояб. (план 25.11 дотягивается до 01.12, соседний 24.11 кончается 30.11 и не попадает).
 * Используется только для показа той же единственной плановой строки в следующем месяце без удвоения сумм.
 */
export function beforeMonth(year: number, month: number): { start: string; end: string } {
    const first = iso(new Date(year, month, 1));
    return { start: shift(first, -OWN_WEEK_DAYS_BACK), end: shift(first, -1) };
}

/**
 * Ожидания месяца по категориям; группы — по дате первой строки. `after` — чтение `afterMonth`: из него берутся только
 * записи к строкам месяца, планы следующего месяца ожиданиями этого не становятся. `before` — чтение `beforeMonth`:
 * из него берутся планы предыдущего месяца, чьё окно «своей недели» заходит в этот месяц, и факты к ним. Объёмы
 * переходящих планов (`total`, заголовок месяца) в этом месяце не удваиваются — они уже учтены в своём месяце.
 */
export function expectationGroups(
    events: FinancialEvent[], year: number, month: number, today: string,
    after: FinancialEvent[] = [], before: FinancialEvent[] = [],
): ExpectationGroup[] {
    const prev = beforeMonth(year, month);
    const ownPlans = datedExpectations(events);
    const ownIds = new Set(ownPlans.map((e) => e.id));
    const carryPlans = datedExpectations(before)
        .filter((e) => !ownIds.has(e.id) && e.date! >= prev.start && e.date! <= prev.end);

    const groups = new Map<string, { own: FinancialEvent[]; carry: FinancialEvent[] }>();
    const add = (e: FinancialEvent, bucket: 'own' | 'carry') => {
        const key = e.type === 'FUND_TRANSFER' ? `fund:${e.targetFundId ?? ''}` : e.categoryId;
        const entry = groups.get(key) ?? { own: [], carry: [] };
        entry[bucket].push(e);
        groups.set(key, entry);
    };
    for (const e of [...carryPlans, ...ownPlans].sort((a, b) => (a.date! < b.date! ? -1 : a.date! > b.date! ? 1 : 0))) {
        add(e, ownIds.has(e.id) ? 'own' : 'carry');
    }

    const factPool = new Map<string, FinancialEvent>();
    for (const f of [...before, ...events, ...after]) {
        if (f.eventKind === 'FACT' && f.parentEventId != null && !factPool.has(f.id)) factPool.set(f.id, f);
    }
    const factsOf = (ids: Set<string>) => [...factPool.values()]
        .filter((f) => ids.has(f.parentEventId!))
        .sort(byRecencyDesc);

    const calWeeks = calendarWeeks(year, month);
    return [...groups].map(([key, { own, carry }]) => {
        const allRows = [...carry, ...own];
        const first = own[0] ?? allRows[0];
        const income = first.type === 'INCOME';
        const fund = first.type === 'FUND_TRANSFER';
        const title = fund ? (first.targetFundName ?? first.categoryName) : first.categoryName;
        // Объём группы — только строки этого месяца: переходящий план прошлого месяца не удваивает сумму.
        const total = sumOf(own);
        const carryOnly = own.length === 0;
        const single = allRows.length === 1;
        const weekly = !carryOnly && isWeekly(own);
        const noteOf = (e: FinancialEvent) => (fund ? transferComment(e) : (e.description?.trim() ?? ''));
        // Одно название у всех строк серии — имя ожидания, а не заметка: в подзаголовок один раз, не пять заметок.
        const firstNote = noteOf(allRows[0]);
        const common = !single && firstNote && allRows.every((e) => noteOf(e) === firstNote) ? firstNote : null;
        // Два и больше разных названий в одной категории — показываем их в подзаголовке листа, чтобы сразу отличать строки.
        const distinctNames = [...new Set(allRows.map(noteOf).filter(Boolean))];
        const money = (n: number) => `${income ? '+' : ''}${rub(n)} ₽`;
        const dated = (d: string) => `${fmtDayShort(d)}, ${dow(d)}`;

        const weeks = calWeeks.flatMap((w, wi): ExpectationWeek[] => {
            const inWeek = own.filter((e) => w.start <= e.date! && e.date! <= w.end);
            const lines = wi === 0 ? [...carry, ...inWeek] : inWeek;
            if (lines.length === 0) return [];
            const allBeforeWeek = lines.every((e) => e.date! < w.start);
            const maxWindowEnd = lines.reduce((m, e) => {
                const end = shift(e.date!, OWN_WEEK_DAYS_BACK);
                return end > m ? end : m;
            }, allBeforeWeek ? '' : w.end);
            const winStart = allBeforeWeek ? lines[0].date! : w.start;
            const winEnd = maxWindowEnd;
            const current = winStart <= today && today <= winEnd;
            const past = winEnd < today;
            const amounts = lines.map((e) => e.plannedAmount ?? 0);
            const range = single ? dated(allRows[0].date!) : rangeLabel(winStart, allBeforeWeek ? winEnd : w.end);
            return [{
                start: w.start, end: w.end, current, past, lines, range,
                label: single ? range : current ? `Эта неделя, ${range}` : past ? `${range}, прошла` : range,
                planned: sumOf(lines),
                each: lines.length > 1 && amounts.every((a) => a === amounts[0]) ? amounts[0] : null,
                recorded: lines.reduce((s, e) => s + (e.linkedFactsAmount ?? 0), 0),
                records: factsOf(new Set(lines.map((e) => e.id))).map((f) => ({
                    id: f.id, name: nameOf(f), when: dateWord(f.date!, today), amount: f.factAmount ?? 0, event: f,
                })),
            }];
        });
        const ahead = weeks.findIndex((w) => !w.past);
        const who = income ? 'Поступления' : 'Траты';
        const prognosis = 'Вышло больше или меньше — ничего не краснеет: ожидание — это прогноз.';
        const namesHead = common ? `«${common}» · `
            : distinctNames.length > 1
                ? `${distinctNames.slice(0, 3).join(', ')}${distinctNames.length > 3 ? ` и ещё ${distinctNames.length - 3}` : ''} · `
                : '';
        const subtitle = carryOnly
            ? `ожидание с ${fmtDayShort(carry[0].date!)} · ${namesHead}около ${money(sumOf(carry))}`
            : `ожидание · ${namesHead}${single ? `около ${money(total)} · ${dated(first.date!)}`
                : weekly ? `${EVERY[parse(first.date!).getDay()]} по ${money(first.plannedAmount ?? 0)}`
                    : `около ${money(total)} в ${IN_MONTH[month]}`}`;
        return {
            key, title, income, first, total, single, weeks,
            preset: fund ? { type: first.type, targetFundId: first.targetFundId } : { type: first.type, categoryId: first.categoryId },
            caption: carryOnly ? `с ${fmtDayShort(carry[0].date!)}` : weekly ? `${money(first.plannedAmount ?? 0)} · неделя` : `≈ ${money(total)}`,
            subtitle,
            open: ahead === -1 ? weeks.length - 1 : ahead,
            notes: common ? [] : allRows.filter((e) => noteOf(e))
                .map((e) => `${dayLabel(e.date!)} — ${money(e.plannedAmount ?? 0)} «${noteOf(e)}»`),
            // Перевод к ожиданию сам не встаёт: правило привязки — у записей расхода и дохода (ExpectationMatch).
            footnote: fund ? prognosis
                : single ? `${who} категории «${title}» встают к этой строке, даже если пришлись раньше ${parse(allRows[0].date!).getDate()}-го. ${prognosis}`
                    : `${who} категории «${title}» сами встают к ожиданию своей недели. Прошедшая неделя в число не входит — это был прогноз, а не долг.`,
        };
    });
}

/**
 * Куда пишет «Записать» и кружок с «+».
 * * Явно выбранная строка в сетке или листе (`line` передан) всегда пишет к этой строке (`POST /events/{planId}/facts`),
 *   чтобы сохранять конкретный `parentEventId`, когда в одной категории несколько названий или строк (включая доход,
 *   архивную категорию и перевод в копилку).
 * * Кружок с «+» без выбранной строки (`line` не передан) сохраняет действующее правило: трата и доход — форма «+»
 *   с категорией (сервер подбирает строку по ExpectationMatch); перевод в копилку, архивная категория и категория-бронь
 *   (`viaForm`) — запись к строке по умолчанию (первая строка открытой недели, ревью Codex на #233).
 */
export const recordTo = (g: ExpectationGroup, line?: FinancialEvent,
    viaForm?: ReadonlySet<string>): { planId: string } | { preset: ExpectationGroup['preset'] } => {
    if (line) return { planId: line.id };
    const fallback = g.weeks[g.open]?.lines[0] ?? g.first;
    return g.preset.type === 'FUND_TRANSFER' || (viaForm && !viaForm.has(g.preset.categoryId ?? ''))
        ? { planId: fallback.id } : { preset: g.preset };
};

/**
 * «14 строк · 53 100 ₽» — заголовок «Ожидания месяца». Счёт и сумма — по одному набору строк: есть доходные —
 * «уйдёт X · придёт Y» (ANO-227; было: доход в счёте строк, а сумма только расходов). Ожиданий нет — null.
 */
export function expectationsHeader(events: FinancialEvent[]): string | null {
    const rows = datedExpectations(events);
    if (rows.length === 0) return null;
    const out = sumOf(rows.filter((e) => e.type !== 'INCOME'));
    const inc = rows.filter((e) => e.type === 'INCOME');
    const count = `${rows.length} ${ruPlural(rows.length, ['строка', 'строки', 'строк'])}`;
    return inc.length === 0
        ? `${count} · ${rub(out)} ₽`
        : `${count} · уйдёт ${rub(out)} ₽ · придёт ${rub(sumOf(inc))} ₽`;
}
