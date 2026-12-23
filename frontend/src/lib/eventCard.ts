import type {
    EventType, FactPreview, FinancialEvent, FinancialEventCreateDto, Priority, RecurringConfig, ScopeEnum, StandaloneFactCreateDto,
} from '../types/api';
import { fmtDayShort } from './format';
import { bookingOf, isoDayOfWeek, repeatLabel, type BookingQuery, type CategoryChip } from './quickAdd';

/**
 * Карточка записи и плана и правка той же формой (срез 3 пп. 2, 16–18; доски S3-E2a, S3-E2b, S3-E1a, S3-E1b, S3-W2):
 * серия целиком, дубль «Ещё раз сегодня», «Закончить серию», запросы правки.
 */

/** Как строка названа в журнале: перевод — копилкой, иначе название, выражение суммы или категория. */
export const eventName = (e: FinancialEvent): string =>
    e.type === 'FUND_TRANSFER' ? e.targetFundName ?? 'Копилка' : e.description || e.rawInput || e.categoryName || '';

/** Предельная длина комментария к накоплению — ширина `financial_events.description` (V1: VARCHAR(255)). */
export const TRANSFER_COMMENT_MAX = 255;

export const TRANSFER_COMMENT_TOO_LONG = `Комментарий к накоплению — не длиннее ${TRANSFER_COMMENT_MAX} символов.`;

/** Комментарий перевода показывается дословно; исторические «В копилку: …» не угадываем и не скрываем. */
export const transferComment = (e: Pick<FinancialEvent, 'description'>): string => e.description?.trim() ?? '';

const pad = (n: number) => String(n).padStart(2, '0');
const daysIn = (y: number, m: number) => new Date(y, m, 0).getDate();
const withYear = (iso: string) => `${fmtDayShort(iso)} ${iso.slice(0, 4)}`;

/** «сегодня, 12 нояб.», «вчера, 11 нояб.», «1 нояб.»; другой год — с годом. */
export function dayLabel(iso: string, today: string): string {
    const [y, m, d] = today.split('-').map(Number);
    const t = new Date(y, m - 1, d - 1);
    const yesterday = `${t.getFullYear()}-${pad(t.getMonth() + 1)}-${pad(t.getDate())}`;
    const day = iso.slice(0, 4) === today.slice(0, 4) ? fmtDayShort(iso) : withYear(iso);
    return iso === today ? `сегодня, ${day}` : iso === yesterday ? `вчера, ${day}` : day;
}

/** День недели правила для еженедельной серии (ISO 1..7). */
function weeklyDayOf(e: FinancialEvent): number | null {
    if (e.recurringDayOfWeek != null) return e.recurringDayOfWeek;
    const ref = e.recurringStartDate ?? e.date;
    return ref ? isoDayOfWeek(ref) : null;
}

/** Дата дня недели `dow` (1..7) в ISO-неделе, содержащей `iso`. */
const weekRuleDate = (iso: string, dow: number): string => isoShift(iso, dow - isoDayOfWeek(iso));

/**
 * Даты следующих платежей серии после этой строки — как их ставит сервер (`RecurringEventGenerator`): день недели
 * для еженедельной; число правила (в коротком месяце — последний день) для месячной; месяц правила для годовой;
 * не позже конца серии.
 */
export function nextDates(e: FinancialEvent, n = 3): string[] {
    if (!e.recurringRuleId || !e.date) return [];
    if (e.recurringFrequency === 'WEEKLY') {
        const dow = weeklyDayOf(e);
        if (dow == null) return [];
        const base = weekRuleDate(e.date, dow);
        const out: string[] = [];
        for (let i = 1; i <= n; i++) {
            const iso = isoShift(base, i * 7);
            if (e.recurringEndDate && iso > e.recurringEndDate) break;
            out.push(iso);
        }
        return out;
    }
    if (e.recurringDayOfMonth == null) return [];
    const yearly = e.recurringFrequency === 'YEARLY';
    // Год — месяцем правила, как next() сервера: строка, сдвинутая «Только этот», месяц серии не меняет.
    const [y, dm] = e.date.split('-').map(Number);
    const m = yearly ? e.recurringMonthOfYear ?? dm : dm;
    const step = yearly ? 12 : 1;
    const out: string[] = [];
    for (let i = 1; i <= n; i++) {
        const total = y * 12 + m - 1 + i * step;
        const yy = Math.floor(total / 12), mm = total % 12 + 1;
        const iso = `${yy}-${pad(mm)}-${pad(Math.min(e.recurringDayOfMonth, daysIn(yy, mm)))}`;
        if (e.recurringEndDate && iso > e.recurringEndDate) break;
        out.push(iso);
    }
    return out;
}

/**
 * Дата платежа серии в периоде строки по правилу — где сервер её ставит (`RecurringEventGenerator`). У строки,
 * сдвинутой «Изменить этот», — дата правила от бэка (П4): перенесённая в соседний месяц остаётся платежом своего.
 */
function ruleDateOf(e: FinancialEvent): string {
    if (e.ruleDate) return e.ruleDate;
    if (e.recurringFrequency === 'WEEKLY') {
        const dow = weeklyDayOf(e)!;
        return weekRuleDate(e.date!, dow);
    }
    const [y, dm] = e.date!.split('-').map(Number);
    const m = e.recurringFrequency === 'YEARLY' ? e.recurringMonthOfYear ?? dm : dm;
    return `${y}-${pad(m)}-${pad(Math.min(e.recurringDayOfMonth!, daysIn(y, m)))}`;
}

/** Серия в карточке плана (S3-E2b): «Каждую неделю, по средам» / «Каждый месяц, 12-го», начало, конец, три даты дальше. */
export function seriesOf(e: FinancialEvent): { title: string; since: string; until: string; next: string[] } | null {
    if (!e.recurringRuleId || !e.recurringFrequency) return null;
    let title: string;
    if (e.recurringFrequency === 'WEEKLY') {
        const dow = weeklyDayOf(e);
        if (dow == null) return null;
        title = repeatLabel('WEEKLY', e.date ?? e.recurringStartDate ?? '2026-01-05', dow);
    } else {
        if (e.recurringDayOfMonth == null) return null;
        // Подпись — по числу правила, а не строки: у 31-го в феврале строка стоит на 28-е.
        const ruleDay = `2000-${pad(e.recurringMonthOfYear ?? 1)}-${pad(e.recurringDayOfMonth)}`;
        title = repeatLabel(e.recurringFrequency, ruleDay);
    }
    return {
        title,
        since: e.recurringStartDate ? `с ${withYear(e.recurringStartDate)}` : '',
        until: e.recurringEndDate ? `до ${withYear(e.recurringEndDate)}` : 'без конца',
        next: nextDates(e),
    };
}

/**
 * Категория не правится (п. 2): у записи к брони или хотелке — её держит план, у перевода в копилку — копилка.
 * Сервер в этих случаях отвечает 400; форма выбора не предлагает.
 */
export const categoryLocked = (e: FinancialEvent): boolean =>
    e.type === 'FUND_TRANSFER' || (e.parentEventId != null && e.parentPlanPriority !== 'MEDIUM');

/** Пометка удалённой категории; её же бэк дописывает к имени, когда его взяла живая (CategoryService.ARCHIVED). */
const ARCHIVED = ' (в архиве)';

/**
 * Чипы категорий у правки (п. 16): перевод остаётся переводом, расход и доход переводом не становятся; категория
 * строки в архиве — в списке с пометкой, как раньше в листе правки (categoryChoices); у запертой — только она.
 */
export function editChips(chips: { top: CategoryChip[]; rest: CategoryChip[] }, e: FinancialEvent,
                          type: 'EXPENSE' | 'INCOME', loaded: boolean): { top: CategoryChip[]; rest: CategoryChip[] } {
    const keep = (c: CategoryChip) => c.transfer === (e.type === 'FUND_TRANSFER');
    const top = chips.top.filter(keep);
    const rest = chips.rest.filter(keep);
    const sameType = (e.type === 'INCOME') === (type === 'INCOME');
    if (loaded && sameType && !top.concat(rest).some(c => c.id === e.categoryId)) {
        const name = e.categoryName.endsWith(ARCHIVED) ? e.categoryName : e.categoryName + ARCHIVED;
        rest.push({ id: e.categoryId, name, transfer: e.type === 'FUND_TRANSFER' });
    }
    if (!categoryLocked(e)) return { top, rest };
    return { top: top.concat(rest).filter(c => c.id === e.categoryId), rest: [] };
}

/** Копилка строки остаётся в выборе, даже если в списке её нет (достигнута): правка перевода её не теряет. */
export const withCurrent = <T extends { id: string }>(choices: T[], all: T[], id: string | undefined): T[] =>
    id && !choices.some(c => c.id === id) ? [...choices, ...all.filter(c => c.id === id)] : choices;

/**
 * Что случилось с записью (S3-E2a) — по плану, к которому она встала. Про «Свободно» строка не говорит: изменилось
 * ли оно, зависит от даты строки и сверки остатка (стенд PR 3).
 */
export function factNote(e: FinancialEvent): string | null {
    if (e.eventKind !== 'FACT' || e.type === 'FUND_TRANSFER') return null;
    if (!e.parentEventId) return 'В плане этого не было.';
    const name = e.parentPlanDescription ?? '';
    if (e.parentPlanPriority === 'MEDIUM') return `Встала к ожиданию «${name}».`;
    if (e.parentPlanPriority === 'HIGH') return `По брони «${name}».`;
    if (e.parentPlanPriority === 'LOW') return `К хотелке «${name}».`;
    return `К плану «${name}».`;
}

/** «Ещё раз сегодня» (п. 17): поля образца сегодняшним числом. Связи с планом нет — к ожиданию запись встанет по п. 1. */
export const duplicateOf = (e: FinancialEvent, today: string): StandaloneFactCreateDto => ({
    date: today, categoryId: e.categoryId, type: e.type, factAmount: e.factAmount ?? 0,
    description: e.description ?? undefined, priority: e.priority, rawInput: e.rawInput ?? undefined,
    // Срез 4, п. 17: «Ещё раз» переносит отметку «в кредит».
    onCredit: e.onCredit || undefined,
});

/**
 * Правка записи (п. 2): сумма, название, дата, категория, вид. Та же категория не шлётся — у записи к брони её нельзя.
 * «В кредит» (срез 4, п. 18) — только у расхода без плана: у остальных `undefined`, и поле не шлётся.
 */
export const factEditPatch = (e: FinancialEvent, f: {
    amount: number; description: string; rawInput?: string; date: string; categoryId: string; kind: Priority; onCredit?: boolean;
}) => {
    const description = e.type === 'FUND_TRANSFER'
        ? (f.description.trim() !== transferComment(e) ? f.description.trim() : undefined)
        : (f.description || undefined);
    return {
        factAmount: f.amount, description, rawInput: f.rawInput, date: f.date,
        categoryId: f.categoryId !== e.categoryId ? f.categoryId : undefined, priority: f.kind, onCredit: f.onCredit,
    };
};

/**
 * Правка плана (п. 16): PUT со своим scope. У серии, кроме «Только этот», уходит и повтор: число и месяц — из даты,
 * если её сменили, иначе прежние правила (строка 28 февр. серии 31-го серию на 28-е не переводит), конец — из формы.
 */
export function planEditDto(e: FinancialEvent, f: {
    date: string; categoryId: string; type: Exclude<EventType, 'FUND_TRANSFER'>; amount: number; kind: Priority;
    description: string; rawInput?: string; fundId?: string; endDate: string | null; scope: ScopeEnum;
}): FinancialEventCreateDto {
    const transfer = e.type === 'FUND_TRANSFER';
    const moved = f.date !== e.date;
    const [, m, d] = f.date.split('-').map(Number);
    const recurring: RecurringConfig | undefined = e.recurringRuleId && e.recurringFrequency && f.scope !== 'THIS'
        ? e.recurringFrequency === 'WEEKLY'
            ? {
                frequency: 'WEEKLY',
                dayOfMonth: moved ? d : e.recurringDayOfMonth ?? d,
                monthOfYear: null,
                dayOfWeek: moved ? isoDayOfWeek(f.date) : weeklyDayOf(e) ?? isoDayOfWeek(f.date),
                endDate: f.endDate,
            }
            : {
                frequency: e.recurringFrequency,
                dayOfMonth: moved ? d : e.recurringDayOfMonth ?? d,
                monthOfYear: e.recurringFrequency === 'YEARLY' ? (moved ? m : e.recurringMonthOfYear ?? m) : null,
                endDate: f.endDate,
            }
        : undefined;
    return {
        date: f.date, categoryId: f.categoryId, type: transfer ? 'FUND_TRANSFER' : f.type, plannedAmount: f.amount,
        priority: f.kind, mandatory: e.mandatory,
        description: transfer ? (f.description.trim() || undefined) : (f.description || undefined),
        rawInput: f.rawInput, targetFundId: transfer ? f.fundId : undefined, recurring,
    };
}

/**
 * «Закончить серию» (п. 18): этот платёж последний — конец серии на его дату, остальное как было. Шлётся с FOLLOWING.
 * Строка, сдвинутая «Только этот» раньше числа правила, — конец на число правила: сервер перестраивает период заново,
 * и конец раньше числа не оставил бы в нём строки — ответ 500, серия не кончалась (ревью Codex #236).
 */
export const endSeriesDto = (e: FinancialEvent): FinancialEventCreateDto => ({
    date: e.date!, categoryId: e.categoryId, type: e.type, plannedAmount: e.plannedAmount ?? undefined, priority: e.priority,
    mandatory: e.mandatory, description: e.description ?? undefined, rawInput: e.rawInput ?? undefined,
    targetFundId: e.type === 'FUND_TRANSFER' ? e.targetFundId : undefined,
    recurring: e.recurringFrequency === 'WEEKLY'
        ? {
            frequency: 'WEEKLY',
            dayOfMonth: e.recurringDayOfMonth ?? Number(e.date!.split('-')[2]),
            monthOfYear: null,
            dayOfWeek: weeklyDayOf(e) ?? isoDayOfWeek(e.date!),
            endDate: ruleDateOf(e) > e.date! ? ruleDateOf(e) : e.date,
        }
        : {
            frequency: e.recurringFrequency!, dayOfMonth: e.recurringDayOfMonth!,
            monthOfYear: e.recurringFrequency === 'YEARLY' ? e.recurringMonthOfYear ?? null : null,
            endDate: ruleDateOf(e) > e.date! ? ruleDateOf(e) : e.date,
        },
});

/** У записи по брони строка «По брони «…»» открывает карточку брони (решение 73, п. 11). */
export const opensPlan = (e: FinancialEvent): boolean =>
    e.eventKind === 'FACT' && e.parentEventId != null && e.parentPlanPriority === 'HIGH';

/**
 * «оплачено 23 600» у брони с записями (решение 73, пп. 11, 12): сколько к ней записано. Разницу с планом не считаем и
 * не подсвечиваем — отчёт план-факт не в состоянии по умолчанию (запрет 2).
 */
export function paidNote(e: FinancialEvent): string | null {
    if (e.eventKind !== 'PLAN' || e.priority !== 'HIGH' || !e.linkedFactsAmount) return null;
    return `${e.type === 'INCOME' ? 'получено' : 'оплачено'} ${Math.round(Math.abs(e.linkedFactsAmount)).toLocaleString('ru-RU')}`;
}

const isoShift = (iso: string, days: number): string => {
    const [y, m, d] = iso.split('-').map(Number);
    const n = new Date(y, m - 1, d + days);
    return `${n.getFullYear()}-${pad(n.getMonth() + 1)}-${pad(n.getDate())}`;
};

/**
 * Где искать бронь записи, если её нет в открытом месяце (п. 11): год до записи и год после — бронь оплачивают и с
 * опозданием, и заранее. Поиск журнала не годится — он не отдаёт брони, закрытые записями целиком (`settledByFacts`), а из
 * записи открывают как раз их.
 * ponytail: бронь дальше года от записи не найдётся — карточка записи скажет «Не удалось загрузить»; тогда — запрос брони по id.
 */
export const planWindow = (fact: FinancialEvent): { from: string; to: string } =>
    ({ from: isoShift(fact.date!, -366), to: isoShift(fact.date!, 366) });

/** Вариант в диалоге удаления серии: что именно снимется. */
export interface DeleteScopeOption {
    value: ScopeEnum;
    label: string;
    detail: string;
    disabled?: boolean;
}

/**
 * Тексты диалога удаления серии: называет фактически удаляемые открытые планы, предупреждает про прошлые
 * открытые планы у ALL, прямо говорит, что уже записанные платежи (и остаток копилки) сохранятся, и
 * объясняет отдельный выбор при открытии из формы правки.
 */
export function deleteRecurringCopy(e?: FinancialEvent, fromEdit = false): {
    title: string;
    scopeNote: string | null;
    options: DeleteScopeOption[];
    preservedNote: string;
} {
    const date = e?.date ? fmtDayShort(e.date) : null;
    const hasPartial = (e?.linkedFactsCount ?? 0) > 0;
    const isHead = e?.date != null && e?.recurringStartDate != null && e.date <= e.recurringStartDate;

    const thisDetail = hasPartial
        ? 'По этому плану уже есть записанная оплата — снять отдельно только его нельзя.'
        : `Удалит только открытый план${date ? ` на ${date}` : ''}. Остальные планы серии останутся.`;

    const followingDetail = hasPartial
        ? isHead
            ? `Снимет открытый остаток плана${date ? ` на ${date}` : ''}, удалит следующие открытые планы и остановит серию.`
            : `Снимет открытый остаток плана${date ? ` на ${date}` : ''}, удалит следующие открытые планы и остановит серию. Более ранние открытые планы останутся.`
        : isHead
            ? `Удалит открытые планы${date ? ` с ${date}` : ''} и остановит серию.`
            : `Удалит открытые планы${date ? ` начиная с ${date}` : ''} и остановит серию. Более ранние открытые планы останутся.`;

    const preservedNote = e?.type === 'FUND_TRANSFER'
        ? 'Уже записанные переводы в копилку и её остаток сохранятся — снимутся только открытые планы.'
        : e?.type === 'INCOME'
            ? 'Уже записанные поступления сохранятся — снимутся только открытые планы.'
            : 'Уже записанные платежи сохранятся — снимутся только открытые планы.';

    return {
        title: 'Что удалить из серии?',
        scopeNote: fromEdit
            ? 'Область удаления выбирается отдельно и не зависит от выбора в «Изменить».'
            : null,
        options: [
            {
                value: 'THIS',
                label: `Только этот открытый план${date ? ` (${date})` : ''}`,
                detail: thisDetail,
                disabled: hasPartial,
            },
            {
                value: 'FOLLOWING',
                label: `Этот и следующие открытые планы${date ? ` (с ${date})` : ''}`,
                detail: followingDetail,
            },
            {
                value: 'ALL',
                label: 'Все открытые планы серии',
                detail: 'Удалит все открытые планы серии — в том числе прошлые без оплаты и открытые остатки — и закроет серию.',
            },
        ],
        preservedNote,
    };
}

/** 409 при удалении/пропуске плана с привязанной записью: повтор не поможет — сказать словами. */
export function planDeleteConflict(err: unknown, e: FinancialEvent): string | null {
    const status = (err as { status?: unknown } | null | undefined)?.status;
    if (e.eventKind === 'PLAN' && status === 409) {
        return 'По этому плану уже есть записанная оплата — сначала удали запись или поправь сумму плана.';
    }
    return null;
}

/**
 * Привязка из карточки потом (П3 спринта 9, решение 83): у записи расхода без брони — к ожиданию или без плана — карточка
 * спрашивает сервер о похожих бронях её полями. У траты по брони — «отвязать», у хотелки, дохода, перевода и «частями»
 * подсказки нет.
 */
export function cardBookingQuery(e: FinancialEvent): BookingQuery | null {
    if (e.eventKind !== 'FACT' || e.type !== 'EXPENSE' || e.onCredit || e.date == null || e.factAmount == null) return null;
    if (e.parentEventId != null && e.parentPlanPriority !== 'MEDIUM') return null;
    const description = e.description?.trim();
    return { categoryId: e.categoryId, date: e.date, type: 'EXPENSE', amount: e.factAmount, ...(description ? { description } : {}) };
}

/** Строка карточки: «Это оплата брони «Аренда», 25 дек.?» — касание относит запись к ней. */
export const bookingCardAsk = (b: FactPreview) => `Это оплата ${bookingOf(b)}?`;
