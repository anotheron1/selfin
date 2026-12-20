import type { AnalyticsReport, FinancialEvent, FinancialEventCreateDto, HintsSettings, MultiMonthReport } from '../types/api';
import { planEditDto } from './eventCard';
import { addMonths, repeatOf, type Shift } from './quickAdd';

/**
 * Подсказка к плану и «обычно ~» (П8 спринта 9, спека `2026-12-18-p8-totals-design.md`, 3.2 и 3.3; доски P8-A1, P8-S1).
 * Правило, а не вид, — по образцу lib/monthTotals: «Итоги месяца» и лист категории «По месяцам» (спека 4.4) только
 * рисуют. Подсказка двигает прогноз ожидания к жизни, в обе стороны, и решает человек (решение 83): это не потолок трат
 * (запрет 1), слов «лимит» и «превысил» нет (правило 12).
 */

/** Месяц `YYYY-MM`, сдвинутый на `k`. */
export const addMonth = (month: string, k: number) => addMonths(`${month}-01`, k).slice(0, 7);

/** «обычно ~N» и сумма кнопки: ниже 10 000 — до сотен, выше — до 500 (спека, раздел 2). */
export const roundUsual = (n: number) => (n < 10000 ? Math.round(n / 100) * 100 : Math.round(n / 500) * 500);

/** «около 15 200 в месяц» — пересчёт строки серии в месяц и обратно: до сотен. */
export const roundAround = (n: number) => Math.round(n / 100) * 100;

/** Неделя в месяце: × 52 / 12 (спека 3.2). */
export const WEEKS_IN_MONTH = 52 / 12;

export interface Usual {
    /** Среднее трёх месяцев, без округления. */
    avg: number;
    /** Окно — три полных месяца до просматриваемого; месяц без записей — ноль. */
    months: { month: string; amount: number }[];
}

/**
 * Сколько записано в категории в среднем за три полных месяца до `month` (у октября — июль, август, сентябрь). Только при
 * истории: первая строка человека не позже 1-го числа окна. Иначе — null: о том, что данных мало, экран молчит (правило 5).
 */
export function usualOf(p: { month: string; firstRowDate: string | null; multi: MultiMonthReport; category: string }): Usual | null {
    const from = addMonth(p.month, -3);
    if (p.firstRowDate == null || p.firstRowDate > `${from}-01`) return null;
    const row = p.multi.rows.find(r => r.type === 'CATEGORY' && r.categoryType === 'EXPENSE' && r.label === p.category);
    const months = [0, 1, 2].map(k => addMonth(from, k)).map(month => ({
        month, amount: row?.values.find(v => v.month === month)?.actual ?? 0,
    }));
    return { avg: months.reduce((s, m) => s + m.amount, 0) / 3, months };
}

/**
 * «обычно ~17 000» в пояснении строки «Куда ушло» (3.3): у ожидания прошедшего месяца, при истории, если записи были хотя
 * бы в двух месяцах из трёх.
 * ponytail: у категории, заведённой во втором месяце окна, «обычно» занижено — первый месяц считается нулём; поправить
 * по дате первой записи категории, если встретится.
 */
export function usualNote(p: { month: string; firstRowDate: string | null; multi: MultiMonthReport; category: string }): number | null {
    const u = usualOf(p);
    return u && u.months.filter(m => m.amount > 0).length >= 2 ? roundUsual(u.avg) : null;
}

export interface PlanHint {
    category: string;
    categoryId: string;
    /** Строка серии, с которой пойдёт правка «Этот и дальше», — ближайшая от сегодня; null — у категории нет плана. */
    row: FinancialEvent | null;
    /** Сумма строки серии — в её единицах; null — плана нет. */
    current: number | null;
    usual: Usual;
    /** Что поставить — в единицах серии (у недельной — в неделю); без плана — в месяц. */
    amount: number;
    /** Расхождение в месяц — по нему порядок; у категории без плана — само «обычно». */
    gap: number;
}

/** Строка плана расхода в категории — любого вида: вид серии проверяется отдельно. */
const isPlanOf = (e: FinancialEvent, category: string) => e.eventKind === 'PLAN' && e.type === 'EXPENSE' && e.categoryName === category;

/**
 * Подсказки «План на ноябрь» (3.2) — только у последнего прошедшего месяца и только у ожиданий: брони и хотелки не
 * подстраиваются никогда. Вид — у категории сейчас (`priority` отчёта).
 * * Серия: план категории в месяце — строки одной недельной или ежемесячной серии ожидания, впереди от сегодня у неё есть
 *   строка с суммой; сумма строки в месяц расходится с «обычно» больше чем на 10 %, и месяц расходится со своим планом
 *   больше чем на 10 % в ту же сторону.
 * * Без плана: ни в месяце, ни впереди плана нет, записи — в каждом из трёх месяцев окна и в самом месяце.
 * Сверху — большее расхождение в месяц.
 *
 * @param events записи и планы просматриваемого месяца (`/events`)
 * @param ahead  строки от 1-го числа идущего месяца вперёд: впереди — те, что не раньше сегодня
 */
export function planHints(p: {
    month: string; today: string; report: AnalyticsReport; events: FinancialEvent[]; ahead: FinancialEvent[]; multi: MultiMonthReport;
}): PlanHint[] {
    if (p.month !== addMonth(p.today.slice(0, 7), -1)) return [];
    const out: PlanHint[] = [];
    for (const c of p.report.planFact.categories) {
        if (c.type !== 'EXPENSE' || c.priority !== 'MEDIUM') continue;
        const usual = usualOf({ month: p.month, firstRowDate: p.report.firstRowDate, multi: p.multi, category: c.categoryName });
        if (!usual) continue;
        const plans = p.events.filter(e => isPlanOf(e, c.categoryName));
        const ahead = p.ahead.filter(e => isPlanOf(e, c.categoryName) && e.date != null && e.date >= p.today)
            .sort((a, b) => a.date!.localeCompare(b.date!));
        if (plans.length === 0) {
            const lived = usual.months.every(m => m.amount > 0) && c.fact > 0;
            const id = p.events.find(e => e.categoryName === c.categoryName && e.type === 'EXPENSE')?.categoryId;
            if (c.planned === 0 && ahead.length === 0 && lived && id) {
                out.push({ category: c.categoryName, categoryId: id, row: null, current: null, usual, amount: roundUsual(usual.avg), gap: usual.avg });
            }
            continue;
        }
        // ponytail: только одна серия; строки двух серий или разовые — без подсказки (неясно, что править), разбирать — если встретится
        const rule = plans[0].recurringRuleId;
        const freq = plans[0].recurringFrequency;
        if (!rule || plans.some(e => e.recurringRuleId !== rule || e.priority !== 'MEDIUM')) continue;
        if (freq !== 'WEEKLY' && freq !== 'MONTHLY') continue;
        const row = ahead.find(e => e.recurringRuleId === rule);
        const current = row?.plannedAmount ?? 0;
        // Серию могли переделать в бронь или хотелку «Этот и дальше» — их не трогаем (3.2: «брони и хотелки — никогда»).
        if (!row || row.priority !== 'MEDIUM' || current <= 0 || c.planned <= 0) continue;
        const perMonth = freq === 'WEEKLY' ? current * WEEKS_IN_MONTH : current;
        const up = usual.avg > perMonth;
        const apart = Math.abs(usual.avg - perMonth) > 0.1 * perMonth;
        const monthApart = Math.abs(c.fact - c.planned) > 0.1 * c.planned && (c.fact > c.planned) === up;
        const amount = roundUsual(freq === 'WEEKLY' ? usual.avg / WEEKS_IN_MONTH : usual.avg);
        if (!apart || !monthApart || amount <= 0 || amount === current) continue;
        out.push({ category: c.categoryName, categoryId: row.categoryId, row, current, usual, amount, gap: Math.abs(usual.avg - perMonth) });
    }
    return out.sort((a, b) => b.gap - a.gap || a.category.localeCompare(b.category, 'ru'));
}

/** Видно не больше трёх, остальные свёрнуты в «и ещё одна — Кафе и доставка ›» (3.2). */
export function shownHints(hints: PlanHint[]): { shown: PlanHint[]; rest: PlanHint[]; more: string | null } {
    const shown = hints.slice(0, 3);
    const rest = hints.slice(3);
    return {
        shown, rest,
        more: rest.length === 0 ? null : `и ещё ${rest.length === 1 ? 'одна' : rest.length} — ${rest.map(h => h.category).join(', ')}`,
    };
}

/** Пояснение и кнопка строки — в единицах серии: «обычно ~3 900 в неделю, по плану 3 500 · Поставить 3 900». */
export function hintLine(h: PlanHint, fmt: (n: number) => string): { note: string; button: string } {
    if (!h.row) return { note: `без плана, обычно ~${fmt(h.amount)}`, button: 'Поставить в план' };
    const week = h.row.recurringFrequency === 'WEEKLY' ? ' в неделю' : '';
    return { note: `обычно ~${fmt(h.amount)}${week}, по плану ${fmt(h.current!)}`, button: `Поставить ${fmt(h.amount)}` };
}

// ── «Не сейчас» ──────────────────────────────────────────────────────────────────────────────────────

/** Имя в закрытых подсказках: «План на ноябрь» у октября — `plan-2026-10`. Проходит проверку бэка `[a-z0-9-]{1,32}`. */
export const planHintId = (month: string) => `plan-${month}`;

/** Плашка скрыта до смены последнего прошедшего месяца. Выключатель «Скрыть все» на неё не действует (как ANO-252). */
export const planHintsClosed = (s: HintsSettings, month: string) => s.closed.includes(planHintId(month));

/** «Не сейчас»: пишет `plan-YYYY-MM`, прежний `plan-…` убирает — плашка всегда занимает одно имя из 32. */
export const closePlanHints = (s: HintsSettings, month: string): HintsSettings =>
    ({ ...s, closed: [...s.closed.filter(id => !id.startsWith('plan-')), planHintId(month)] });

// ── Лист «Поставить» — что станет со «Свободно» ─────────────────────────────────────────────────────

/**
 * Сдвиги остатка от «Поставить» — та же арифметика движка, что у строки формы (`freeEffect`, `trajectoryShift`).
 * * Серия: правка «Этот и дальше» с ближайшей строки. Строка впереди до конца расчёта держит свою сумму; после правки —
 *   новую. Строку с записью к ней или исполненную бэк не перестраивает (`findPreservedDatesByRule`), её сдвиг — ноль,
 *   как и у прошедших строк и строк после конца расчёта.
 * * Без плана: новая ежемесячная серия с 1-го числа следующего месяца — каждая её строка до конца расчёта.
 */
export function putShifts(p: { hint: PlanHint; amount: number; ahead: FinancialEvent[]; today: string; horizonEnd: string }): Shift[] {
    if (!p.hint.row) {
        const out: Shift[] = [];
        for (let d = `${addMonth(p.today.slice(0, 7), 1)}-01`; d <= p.horizonEnd; d = addMonths(d, 1)) out.push({ from: d, by: -p.amount });
        return out;
    }
    const rule = p.hint.row.recurringRuleId!;
    return editableRows(p.ahead, rule, p.today).filter(e => e.date! <= p.horizonEnd)
        .map(e => ({ from: e.date!, by: (e.plannedAmount ?? 0) - p.amount }));
}

/** Строки серии с сегодня, которые «Этот и дальше» перестроит: без записи и не исполненные (findPreservedDatesByRule). */
function editableRows(ahead: FinancialEvent[], rule: string, today: string): FinancialEvent[] {
    return ahead.filter(e => e.recurringRuleId === rule && e.eventKind === 'PLAN' && e.date != null && e.date >= today
        && e.status !== 'EXECUTED' && e.linkedFactsCount === 0 && e.factAmount == null)
        .sort((a, b) => a.date!.localeCompare(b.date!));
}

/**
 * Что пишет «Поставить»: у серии — правка «Этот и дальше» с ближайшей строки (вид, описание и конец серии — как были),
 * без плана — новая ежемесячная серия ожидания с `first` (1-е число следующего месяца, seriesFrom).
 */
export function putWrite(hint: PlanHint, amount: number, first: string): { id: string | null; dto: FinancialEventCreateDto } {
    const row = hint.row;
    if (row) {
        return { id: row.id, dto: planEditDto(row, {
            date: row.date!, categoryId: row.categoryId, type: 'EXPENSE', amount, kind: row.priority,
            description: row.description ?? '', endDate: row.recurringEndDate ?? null, scope: 'FOLLOWING',
        }) };
    }
    return { id: null, dto: {
        date: first, categoryId: hint.categoryId, type: 'EXPENSE', plannedAmount: amount, priority: 'MEDIUM',
        recurring: repeatOf('MONTHLY', first, null),
    } };
}

/**
 * С какой строки — первая строка серии, которую правка перестроит (строку с записью или исполненную бэк оставляет, как и
 * putShifts), и прошедшие строки серии этого месяца.
 */
export function seriesFrom(hint: PlanHint, ahead: FinancialEvent[], today: string): { first: string; past: string[] } {
    if (!hint.row) return { first: `${addMonth(today.slice(0, 7), 1)}-01`, past: [] };
    const past = ahead.filter(e => e.recurringRuleId === hint.row!.recurringRuleId && e.eventKind === 'PLAN' && e.date != null
        && e.date < today && e.date.startsWith(today.slice(0, 7))).map(e => e.date!).sort();
    const first = editableRows(ahead, hint.row.recurringRuleId!, today)[0]?.date ?? hint.row.date!;
    return { first, past };
}
