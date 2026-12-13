import type {
    Account, Category, FactPreview, FinancialEvent, Priority, RecurringConfig, RecurringFrequency, TargetFund,
} from '../types/api';
import { fmtDayShort, fmtRub } from './format';
import { ruPlural } from './plural';
import { PRIORITY_DOT_CONFIG } from './priority';

/**
 * Правила формы «+» (срез 3 п. 12, ANO-228; доски Zh2-F8a–c, S3-F1, S3-F4, S3-F8). Одна сумма; кнопки — по дате;
 * повтор — только у плана, число — из даты; вид — от категории; «Накопление» — перевод в копилку.
 */

/** Что делает кнопка: «Запланировать» — план, «Записать» («Отложить» у «Накопления») — запись. */
export type FormAction = 'plan' | 'record';

/**
 * Кнопки по дате: сегодня — «Запланировать» и «Записать» (главная — последняя), впереди — «Запланировать», прошлая —
 * «Записать». Повтор бывает только у плана: включён — кнопка одна, «Запланировать» (замечание 2.3); у прошлой даты
 * плана нет, и повтор не действует.
 */
export function formButtons(date: string, today: string, repeat: boolean): FormAction[] {
    if (date < today) return ['record'];
    if (repeat || date > today) return ['plan'];
    return ['plan', 'record'];
}

/** ISO день недели по локальной дате YYYY-MM-DD: 1 = пн … 7 = вс. */
export function isoDayOfWeek(iso: string): number {
    const [y, m, d] = iso.split('-').map(Number);
    const js = new Date(y, m - 1, d).getDay();
    return js === 0 ? 7 : js;
}

export const WEEKDAYS_PLURAL = [
    'по понедельникам', 'по вторникам', 'по средам', 'по четвергам', 'по пятницам', 'по субботам', 'по воскресеньям',
] as const;

/**
 * Повтор с числом/днём недели из даты формы — берётся при отправке, поэтому смена даты меняет и день (ошибка Fab.tsx:51).
 *
 * @param day число помесячного повтора, если оно не из даты: возвраты покупки 31-го с первым 28 февр. (решение 72)
 */
export function repeatOf(frequency: RecurringFrequency, date: string, endDate: string | null, day?: number): RecurringConfig {
    const [, m, d] = date.split('-').map(Number);
    if (frequency === 'WEEKLY') {
        return { frequency, dayOfMonth: d, monthOfYear: null, dayOfWeek: isoDayOfWeek(date), endDate, startDate: date };
    }
    const dayOfMonth = frequency === 'MONTHLY' && day != null ? day : d;
    return { frequency, dayOfMonth, monthOfYear: frequency === 'YEARLY' ? m : null, endDate, startDate: date };
}

/** «Каждую неделю, по средам», «Каждый месяц, 19-го», «Каждый год, 19 нояб.» (S3-F8). */
export function repeatLabel(frequency: RecurringFrequency, date: string, day?: number): string {
    if (frequency === 'WEEKLY') {
        const dow = day != null && day >= 1 && day <= 7 ? day : isoDayOfWeek(date);
        return `Каждую неделю, ${WEEKDAYS_PLURAL[dow - 1]}`;
    }
    return frequency === 'YEARLY'
        ? `Каждый год, ${fmtDayShort(date)}`
        : `Каждый месяц, ${day ?? Number(date.split('-')[2])}-го`;
}

/** Сохранять можно с суммой (ошибка quickAdd.ts:38: расход без суммы становился планом с «—») и категорией, у
 *  «Накопления» — с копилкой. */
export function canSubmitQuickAdd(p: { amount: number | null; categoryId?: string; transfer: boolean; fundId?: string }): boolean {
    if (p.amount == null || p.amount <= 0) return false;
    return p.transfer ? !!p.fundId : !!p.categoryId;
}

/** Вид по умолчанию — от категории: бронь, ожидание или хотелка. */
export const kindOf = (c: Category | undefined): Priority => c?.priority ?? 'MEDIUM';

/** Чип категории: у «Накопления» — перевод в копилку. */
export interface CategoryChip { id: string; name: string; transfer: boolean }

/** «Накопление», пока системной категории ещё нет: сервер заведёт её первым переводом (CategoryService.systemCategory). */
export const SAVINGS_ID = 'savings';
const SAVINGS_NAME = 'Накопление';

/** Сколько категорий на виду, остальные — за «ещё N ▾» (S3-F4). */
export const TOP_CATEGORIES = 6;

/**
 * Категории типа в порядке сервера (п. 14: частые первыми — сортирует сервер, форма не пересортировывает, ошибка
 * Fab.tsx:75): шесть первых на виду, остальные — по алфавиту. У расходов есть «Накопление» (ANO-259): системная
 * стоит на своём месте, а пока её нет — последней.
 */
/** Копилка, на которую «Свободно» само держит взносы (PocketInputAssembler, п. 2а): зафиксированная цель-накопление с датой и суммой. */
export const fundReserved = (f: TargetFund | undefined) =>
    f != null && f.wishlistStatus === 'FIXED' && f.purchaseType === 'SAVINGS' && f.targetDate != null && f.targetAmount != null;

/**
 * Выбранный чип. Заглушка «Накопления» (SAVINGS_ID — форма открыта «Отложить сюда» с листа карты) — своя категория человека,
 * если она есть: иначе ни один чип не выбран и «в копилку» не показано (найдено на стенде PR 4 среза 4).
 */
export const chipOf = (all: CategoryChip[], id: string | undefined): CategoryChip | undefined =>
    all.find(c => c.id === id) ?? (id === SAVINGS_ID ? all.find(c => c.transfer) : undefined);

export function categoryChips(categories: Category[], type: 'EXPENSE' | 'INCOME'): { top: CategoryChip[]; rest: CategoryChip[] } {
    const chips: CategoryChip[] = categories.filter(c => c.type === type)
        .map(c => ({ id: c.id, name: c.name, transfer: c.systemKind === 'FUND_TRANSFER' }));
    if (type === 'EXPENSE' && !chips.some(c => c.transfer)) chips.push({ id: SAVINGS_ID, name: SAVINGS_NAME, transfer: true });
    return {
        top: chips.slice(0, TOP_CATEGORIES),
        rest: chips.slice(TOP_CATEGORIES).sort((a, b) => a.name.localeCompare(b.name, 'ru')),
    };
}

/** Сдвиг остатка: с какого дня и на сколько. */
export type Shift = { from: string; by: number };

/**
 * «Свободно» — самый низкий остаток до конца расчёта: изменение сдвигает остаток со своей даты, а «Свободно» — на столько,
 * на сколько сдвинулся минимум (ревью Codex #235: трата или возврат после минимума его не трогают). Нет траектории —
 * сумма сдвигов, как если бы минимум был в конце.
 */
export function trajectoryShift(trajectory: { date: string; balance: number }[] | undefined, horizonEnd: string | undefined,
                                shifts: Shift[]): number {
    const points = (trajectory ?? []).filter(t => horizonEnd == null || t.date <= horizonEnd);
    if (points.length === 0) return shifts.reduce((s, x) => s + x.by, 0);
    const at = (t: { date: string; balance: number }) => t.balance + shifts.filter(s => s.from <= t.date).reduce((s, x) => s + x.by, 0);
    return Math.min(...points.map(at)) - Math.min(...points.map(t => t.balance));
}

/** Что будет со «Свободно»: с чего начать фразу, на сколько оно изменится и, если надо, своими словами — как. */
export interface FreeEffect { lead: string; delta: number; tail?: string }

/**
 * Что будет со «Свободно» после главной кнопки (п. 12, решение 43 — на пробу). Строку ожидания называет сервер
 * (`fact-preview`, правило привязки п. 1), здесь — только арифметика движка над ней:
 * * запись уменьшает остаток на свою сумму, если сделана после сверки; до сверки она уже в числе банка;
 * * встав к строке ожидания, запись снимает с неё удержание — на свою сумму, не больше остатка строки, — но только если
 *   строка ещё держится: не прошла (прошедшее ожидание не держится) и не позже конца расчёта «Свободно»;
 * * план держит свою сумму с сегодняшнего дня, если его дата не позже конца расчёта;
 * * перевод в копилку откладывает сумму.
 * У дохода к строке ответа нет: полученный по плану доход может сдвинуть сам расчёт до следующего дохода.
 */
export function freeEffect(p: {
    action: FormAction | 'transfer';
    type: 'EXPENSE' | 'INCOME';
    kind: Priority;
    amount: number | null;
    date: string;
    today: string;
    checkpointDate: string | null;
    horizon: { endDate: string; label: string } | null;
    line: FactPreview | null;
    fundName?: string;
    /** Траектория «Свободно» (`/pocket`): по ней — сдвиг минимума. Нет — сумма сдвигов, как если бы минимум был в конце. */
    trajectory?: { date: string; balance: number }[];
    /** План с повтором: серия заводится целиком, и в расчёт могут войти несколько платежей. */
    repeat?: boolean;
    /** Копилка, на которую движок сам держит взносы: перевод их уменьшит, и «Свободно» изменится не на сумму. */
    fundReserved?: boolean;
    /** Строка — бронь, к которой человек отнёс запись (П3): прошедшая держится до сверки, как просрочка у движка. */
    booking?: boolean;
}): FreeEffect | null {
    const a = p.amount;
    if (a == null || a <= 0) return null;
    const inRange = (d: string) => p.horizon == null || d <= p.horizon.endDate;
    const minShift = (shifts: Shift[]) => trajectoryShift(p.trajectory, p.horizon?.endDate, shifts);
    // ponytail: у копилки с взносами строки нет — перевод пересчитывает взносы (ревью Codex #235); посчитать — когда понадобится
    if (p.action === 'transfer' && p.fundReserved) return null;
    if (p.action === 'transfer') return { lead: `В копилку «${p.fundName ?? ''}»`, delta: minShift([{ from: p.today, by: -a }]) };
    if (p.action === 'plan') {
        if (p.type === 'INCOME') return null;
        const lead = `${PRIORITY_DOT_CONFIG[p.kind].name} на ${fmtDayShort(p.date)}`;
        if (!inRange(p.date)) return { lead, delta: 0, tail: `сейчас не изменится: оно считается ${p.horizon!.label}` };
        // ponytail: у серии строки нет — платежей до конца расчёта может быть несколько (ревью Codex #235); посчитать — когда понадобится
        if (p.repeat) return null;
        const delta = minShift([{ from: p.date, by: -a }]);
        return delta < 0 ? { lead, delta, tail: `меньше уже сейчас, на ${fmtRub(-delta)}` } : { lead, delta };
    }
    const sign = p.type === 'INCOME' ? 1 : -1;
    if (p.type === 'INCOME' && p.line) return null;
    const before = p.checkpointDate != null && p.date < p.checkpointDate;
    // Прошедшая бронь держится, пока её не снимет сверка (движок: просрочка строго после даты сверки); ожидание — нет.
    const overdue = p.booking && p.line != null && p.line.date < p.today;
    const held = p.line != null && (overdue
        ? p.checkpointDate == null || p.line.date > p.checkpointDate
        : p.line.date >= p.today && inRange(p.line.date));
    const rest = held ? Math.max(0, p.line!.plannedAmount - p.line!.recorded) : 0;
    const delta = minShift([
        ...(before ? [] : [{ from: p.today, by: sign * a }]),
        ...(rest > 0 ? [{ from: overdue ? p.today : p.line!.date, by: -sign * Math.min(a, rest) }] : []),
    ]);
    const lead = p.line ? `Трата встанет к ${p.booking ? 'брони' : 'ожиданию'} «${p.line.name}»`
        : before ? `Это было до сверки остатка ${fmtDayShort(p.checkpointDate!)}`
        : 'В плане этого не было';
    return { lead, delta };
}

const change = (delta: number) => (delta < 0 ? `меньше на ${fmtRub(-delta)}` : `больше на ${fmtRub(delta)}`);

/** Строка над кнопкой: «В плане этого не было — «Свободно» меньше на 1 200 ₽.» */
export function effectLine(e: FreeEffect | null): string | null {
    if (!e) return null;
    const line = `${e.lead} — «Свободно» ${e.tail ?? (e.delta === 0 ? 'не изменится' : change(e.delta))}`;
    // «до зарплаты 25 нояб.» уже кончается точкой сокращения
    return line.endsWith('.') ? line : `${line}.`;
}

/** Строка после записи (S3-F3): «Свободно» не изменилось / меньше на X. */
export function afterLine(e: FreeEffect | null): string | null {
    if (!e) return null;
    return e.delta === 0 ? '«Свободно» не изменилось.' : `«Свободно» ${change(e.delta)}.`;
}

/// ── Бронь (П3 спринта 9, решение 83): selfin подсказывает, решает человек ─────────────────────────────────────────

/** Запрос похожих броней (`GET /events/booking-match`); правило сходства — у сервера, здесь только что спросить. */
export interface BookingQuery { categoryId: string; date: string; type: 'EXPENSE'; amount: number; description?: string }

/**
 * Форма спрашивает о брони у новой записи расхода, когда собраны категория и сумма. У правки, плана, перевода, дохода и
 * «Частями» подсказки нет: запись «частями» в плане не бывает (срез 4, п. 1).
 */
export function bookingQuery(p: {
    isNew: boolean; record: boolean; transfer: boolean; type: 'EXPENSE' | 'INCOME'; categoryId?: string; amount: number | null;
    description: string; date: string; credit: boolean;
}): BookingQuery | null {
    if (!p.isNew || !p.record || p.transfer || p.type !== 'EXPENSE' || p.credit || !p.categoryId || p.amount == null || p.amount <= 0) {
        return null;
    }
    const description = p.description.trim();
    return { categoryId: p.categoryId, date: p.date, type: 'EXPENSE', amount: p.amount, ...(description ? { description } : {}) };
}

/** Бронь словами без падежей: имя — в кавычках, дата — её. */
export const bookingOf = (b: FactPreview) => `брони «${b.name}», ${fmtDayShort(b.date)}`;

/** Тихая строка формы: вопрос, касание — согласие (решение 83). */
export const bookingAsk = (b: FactPreview) => `Похоже на бронь «${b.name}», ${fmtDayShort(b.date)} — это оплата?`;

/** Та же строка после касания: запись уйдёт к брони. */
export const bookingYes = (b: FactPreview) => `Оплата ${bookingOf(b)}`;


/**
 * Копилки, в которые перевод возможен, и сколько не показано, потому что они лежат на основной карте.
 *
 * Достигнутые копилки прячутся, как и прежде. Копилка на своём счёте перевод принимает с среза 4
 * (PR 2): основная меньше, её счёт больше — так работает «Отложить сюда» с карты. Копилка на основной
 * перевода не принимает (сервер — 400): деньги и так на ней; её правила — НЗ, PR 6.
 */
export function transferFundChoice(funds: TargetFund[], mainId: string | undefined): { choices: TargetFund[]; onMain: number } {
    // НЗ на основной — уровень, а не отложенные деньги: перевода не принимает (сервер — 400; срез 4, п. 7).
    const open = funds.filter(f => f.status !== 'REACHED' && !(f.reserve && f.accountId == null));
    const onMain = (f: TargetFund) => mainId != null && f.accountId === mainId;
    return { choices: open.filter(f => !onMain(f)), onMain: open.filter(onMain).length };
}

/** Строка под списком копилок — почему копилки на основной в нём нет. */
export const ON_MAIN_NOTE = 'Копилок на основной карте здесь нет: деньги в них и так на ней.';

/// ── «Частями» (срез 4, пп. 17–18, доски S4-K1, S4-K2; решение 72) ──────────────────────────────────────────────────

/**
 * Галочка «Частями» — у расхода без плана (п. 1): у новой записи — пока есть «Записать» (у плана отметки нет), у
 * правки — у записи расхода, которая не встала к плану. Сервер в остальных случаях отвечает 400.
 */
export function creditOffered(p: {
    type: 'EXPENSE' | 'INCOME'; transfer: boolean; buttons: FormAction[]; edit?: FinancialEvent;
}): boolean {
    if (p.edit) return p.edit.eventKind === 'FACT' && p.edit.type === 'EXPENSE' && !p.edit.parentEventId;
    return p.type === 'EXPENSE' && !p.transfer && p.buttons.includes('record');
}

/**
 * Запись уводит «Свободно» ниже нуля, а до неё оно было не ниже (решение 72). Уже в минусе — нет: иначе вопрос стоял бы
 * на каждой трате.
 *
 * @param free «Свободно» сейчас (`/pocket`); null — ещё не пришло
 * @param delta сдвиг «Свободно» обычной записью (`freeEffect`); null — строки нет
 */
export const goesNegative = (free: number | null, delta: number | null): boolean =>
    free != null && delta != null && free >= 0 && free + delta < 0;

/** Запись уведёт «Свободно» в минус, а отметки нет — форма спрашивает «Частями?». */
export const creditAsks = (free: number | null, delta: number | null, onCredit: boolean): boolean =>
    !onCredit && goesNegative(free, delta);

/**
 * «Частями» в форме: отметка действует, только если галочка предложена; вопрос — у новой записи с «Записать», когда
 * запись уведёт «Свободно» в минус; пометка под суммой — у новой записи с отметкой и той же суммой.
 */
export function creditForm(p: {
    offered: boolean; isNew: boolean; record: boolean; onCredit: boolean; free: number | null; delta: number | null;
}): { credit: boolean; asks: boolean; over: boolean } {
    const credit = p.offered && p.onCredit;
    return {
        credit,
        asks: p.isNew && p.offered && p.record && creditAsks(p.free, p.delta, p.onCredit),
        over: p.isNew && credit && goesNegative(p.free, p.delta),
    };
}

/**
 * Строка над кнопкой (S4-K1, S4-G4): частями — что будет; запись уведёт «Свободно» в минус — вопрос; перевод в копилку
 * на своём счёте — что станет на картах и на счёте, потом «Свободно»; иначе — что со «Свободно». Правка — всегда о
 * «Свободно».
 */
export function formLine(p: {
    isNew: boolean; record: boolean; credit: boolean; asks: boolean; transfer: boolean; returns?: ReturnsState;
    fund?: { name: string; account?: Pick<Account, 'name' | 'kind'> }; amount: number | null; effect: FreeEffect | null;
}): string | null {
    if (p.isNew && p.credit && p.record) return RETURNS_LINE[p.returns ?? 'none'];
    if (p.asks) return CREDIT_ASK;
    if (p.isNew && p.transfer && p.fund?.account && p.amount != null && p.amount > 0) {
        return [accountFundLine(p.fund.name, p.fund.account, p.amount), afterLine(p.effect)].filter(Boolean).join(' ');
    }
    return effectLine(p.effect);
}

export const CREDIT_EFFECT = 'Частями: «Свободно» не изменится. Выбери срок — возвраты встанут в план.';
export const CREDIT_RETURNS_EFFECT = 'Частями: «Свободно» не изменится, его уменьшат возвраты.';
export const CREDIT_RETURNS_INCOMPLETE = 'Частями: «Свободно» не изменится. Укажи, по сколько и до когда, — возвраты встанут в план.';
export const CREDIT_RETURNS_PAST = 'Частями: «Свободно» не изменится. Возвраты этого срока уже в прошлом — в план они не встанут.';

/** Что с возвратами в форме: срока нет, план будет, «своё» не дописано, все возвраты срока в прошлом. */
export type ReturnsState = 'none' | 'planned' | 'incomplete' | 'past';

const RETURNS_LINE: Record<ReturnsState, string> = {
    none: CREDIT_EFFECT, planned: CREDIT_RETURNS_EFFECT, incomplete: CREDIT_RETURNS_INCOMPLETE, past: CREDIT_RETURNS_PAST,
};

/**
 * Срок выбран, а возвратов нет — строка говорит почему, а не «Выбери срок» (мелочь 3 ревью #262): у «своё» не хватает
 * суммы или даты — incomplete; иначе все возвраты срока уже прошли (покупка задним числом) — past.
 */
export function returnsState(term: Term | null, returns: Returns | null, own: { per: number | null; end: string | null }): ReturnsState {
    if (term == null) return 'none';
    if (returns) return 'planned';
    return term === 'own' && (own.per == null || own.per <= 0 || !own.end) ? 'incomplete' : 'past';
}
export const CREDIT_ASK = '«Свободно» уйдёт в минус. Вернёшь частями?';
export const CREDIT_OVER_NOTE = '«Свободно» ушло бы в минус — отметка стоит';

/** Строка после записи частями без возвратов (S4-K2); рядом — «Запланировать возвраты» и «Отменить». */
export const creditWritten = (name: string, amount: number): string =>
    `Частями: ${name}, ${fmtRub(amount)}. «Свободно» не изменилось.`;

/** Покупка записана, а план возвратов — нет: строка зовёт запланировать их, а не молчит. */
export const returnsFailed = (name: string, amount: number): string =>
    `Частями: ${name}, ${fmtRub(amount)}. Возвраты не записались — запланируй их.`;

/** Сроки возвратов чипами (решение 72): «2 · 3 · 4 · 6 · 12 мес · своё». */
export const TERMS = [2, 3, 4, 6, 12] as const;
export type Term = number | 'own';

/** Дата через n месяцев тем же числом; нет такого числа — последний день месяца (как `LocalDate.plusMonths`). */
export function addMonths(iso: string, n: number): string {
    const [y, m, d] = iso.split('-').map(Number);
    const total = y * 12 + (m - 1) + n;
    const ny = Math.floor(total / 12);
    const nm = total % 12 + 1;
    const day = Math.min(d, new Date(Date.UTC(ny, nm, 0)).getUTCDate());
    return `${ny}-${String(nm).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

/** Номер первого возврата: через месяц тем же числом, но не раньше сегодня (`CreditPaymentService.firstPaymentFrom`). */
function firstMonth(date: string, today: string): number {
    let k = 1;
    while (addMonths(date, k) < today) k++;
    return k;
}

/** Первый возврат покупки — для «Запланировать возвраты». */
export const firstReturn = (date: string, today: string): string => addMonths(date, firstMonth(date, today));

/** План возвратов: по сколько, с какого дня, по какой, сколько раз; день — число покупки. */
export interface Returns { per: number; first: string; last: string; count: number; dayOfMonth: number }

/**
 * Возвраты покупки частями (решение 72): срок — сумма на срок, вверх до рубля, первый — через месяц тем же числом;
 * «своё» — «по … ₽, до …». Прошедшие месяцы не ставятся — как у кредита в «Примерить». Сказать нечего — null.
 */
export function returnsOf(p: {
    amount: number | null; date: string; today: string; term: Term | null; own?: { per: number | null; end: string | null };
}): Returns | null {
    if (p.term == null || p.amount == null || p.amount <= 0) return null;
    const k = firstMonth(p.date, p.today);
    let per: number;
    let n: number;
    if (p.term === 'own') {
        const end = p.own?.end;
        if (p.own?.per == null || p.own.per <= 0 || !end) return null;
        per = p.own.per;
        // ponytail: перебор месяцев — конец «своё» вводят руками, 600 — потолок от опечатки в годе
        n = k - 1;
        while (n < 600 && addMonths(p.date, n + 1) <= end) n++;
    } else {
        per = Math.ceil(p.amount / p.term);
        n = p.term;
    }
    if (n < k) return null;
    return { per, first: addMonths(p.date, k), last: addMonths(p.date, n), count: n - k + 1, dayOfMonth: Number(p.date.slice(8)) };
}

/** Повтор плана возвратов: каждый месяц числом покупки, с первого по последний. */
export const returnsRecurring = (r: Returns): RecurringConfig =>
    ({ frequency: 'MONTHLY', dayOfMonth: r.dayOfMonth, monthOfYear: null, startDate: r.first, endDate: r.last });

/** «В плане 6 возвратов по 41 667 ₽ с 1 янв.» */
export function returnsLine(r: Returns): string {
    const from = fmtDayShort(r.first);
    const n = ruPlural(r.count, ['возврат', 'возврата', 'возвратов']);
    return `В плане ${r.count} ${n} по ${fmtRub(r.per)} с ${from}${from.endsWith('.') ? '' : '.'}`;
}

/**
 * «Накопление» в копилку на своём счёте (п. 20, S4-G4): деньги уходят с основной на счёт копилки. На накопительном —
 * словами доски, на другой карте с остатком — её именем.
 */
export function accountFundLine(fundName: string, account: Pick<Account, 'name' | 'kind'>, amount: number): string {
    const where = account.kind === 'DEPOSIT' ? 'на накопительном' : `на «${account.name}»`;
    const lying = account.kind === 'DEPOSIT' ? where : `на карте «${account.name}»`;
    return `«${fundName}» ${lying}: на картах станет на ${fmtRub(amount)} меньше, ${where} — на ${fmtRub(amount)} больше.`;
}
