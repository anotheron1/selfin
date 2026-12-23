import { describe, expect, it } from 'vitest';
import type { FinancialEvent } from '../types/api';
import {
    categoryLocked, dayLabel, deleteRecurringCopy, duplicateOf, editChips, eventName, endSeriesDto, factEditPatch, factNote, nextDates,
    bookingCardAsk, cardBookingQuery, opensPlan, paidNote, planDeleteConflict, planEditDto, planWindow, seriesOf, transferComment, withCurrent,
} from './eventCard';

const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: 'e', date: '2026-11-12', categoryId: 'c', categoryName: 'Жильё и быт', type: 'EXPENSE', plannedAmount: 25000,
    factAmount: null, status: 'PLANNED', priority: 'HIGH', description: 'Аренда', rawInput: null,
    createdAt: '2026-11-01T09:00:00', eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0,
    linkedFactsAmount: null, parentPlanDescription: null, ...over,
});
const series = (over: Partial<FinancialEvent> = {}) => ev({
    recurringRuleId: 'r', recurringFrequency: 'MONTHLY', recurringDayOfMonth: 12, recurringMonthOfYear: null,
    recurringStartDate: '2026-03-12', recurringEndDate: null, ...over,
});
const fact = (over: Partial<FinancialEvent> = {}) => ev({
    eventKind: 'FACT', status: 'EXECUTED', plannedAmount: null, factAmount: 1240, priority: 'MEDIUM',
    categoryName: 'Продукты', description: 'Пятёрочка', ...over,
});

/** Срез 3 п. 18 (ANO-130): серия в карточке — правило, начало, конец или «без конца», три следующие даты. */
describe('seriesOf', () => {
    it('месяц: «Каждый месяц, 12-го», с какой даты, без конца, три даты дальше', () => {
        expect(seriesOf(series())).toEqual({
            title: 'Каждый месяц, 12-го', since: 'с 12 мар. 2026', until: 'без конца',
            next: ['2026-12-12', '2027-01-12', '2027-02-12'],
        });
    });
    it('год: число и месяц из правила, конец — датой', () => {
        const s = seriesOf(series({ recurringFrequency: 'YEARLY', recurringMonthOfYear: 11, recurringEndDate: '2030-11-12' }));
        expect(s?.title).toBe('Каждый год, 12 нояб.');
        expect(s?.until).toBe('до 12 нояб. 2030');
        expect(s?.next).toEqual(['2027-11-12', '2028-11-12', '2029-11-12']);
    });
    it('строка 28 февр. серии 31-го — подпись по правилу: «31-го»', () => {
        expect(seriesOf(series({ date: '2027-02-28', recurringDayOfMonth: 31 }))?.title).toBe('Каждый месяц, 31-го');
    });
    it('неделя: подпись по дню недели правила и три даты с переходом месяца и года', () => {
        const w = series({
            date: '2026-12-23', recurringFrequency: 'WEEKLY', recurringDayOfMonth: 23, recurringDayOfWeek: 3,
            recurringStartDate: '2026-12-02', recurringEndDate: null,
        });
        expect(seriesOf(w)).toEqual({
            title: 'Каждую неделю, по средам', since: 'с 2 дек. 2026', until: 'без конца',
            next: ['2026-12-30', '2027-01-06', '2027-01-13'],
        });
    });
    it('не серия — нет блока', () => {
        expect(seriesOf(ev({}))).toBeNull();
    });
});

describe('nextDates', () => {
    it('31-е в коротком месяце — последний день, как у сервера (RecurringEventGenerator)', () => {
        expect(nextDates(series({ date: '2027-01-31', recurringDayOfMonth: 31 })))
            .toEqual(['2027-02-28', '2027-03-31', '2027-04-30']);
    });
    it('строка в коротком месяце — следующая снова на число правила, а не на её день', () => {
        expect(nextDates(series({ date: '2027-02-28', recurringDayOfMonth: 31 }))[0]).toBe('2027-03-31');
    });
    it('серия кончается — дат меньше трёх', () => {
        expect(nextDates(series({ recurringEndDate: '2027-01-12' }))).toEqual(['2026-12-12', '2027-01-12']);
    });
    it('годовая, строка сдвинута «Только этот» на апрель — дальше месяц правила, март', () => {
        expect(nextDates(series({ recurringFrequency: 'YEARLY', recurringMonthOfYear: 3, date: '2026-04-15' })))
            .toEqual(['2027-03-12', '2028-03-12', '2029-03-12']);
    });
    it('недельная серия: сдвинутая «Только этот» строка не меняет день недели в nextDates и endSeriesDto', () => {
        // Правило по пятницам (5), строка сдвинута на среду 2026-12-16
        const moved = series({
            date: '2026-12-16', recurringFrequency: 'WEEKLY', recurringDayOfMonth: 4, recurringDayOfWeek: 5,
            recurringStartDate: '2026-12-04', recurringEndDate: '2027-01-01',
        });
        expect(nextDates(moved)).toEqual(['2026-12-25', '2027-01-01']);
        expect(endSeriesDto(moved).recurring).toEqual({
            frequency: 'WEEKLY', dayOfMonth: 4, monthOfYear: null, dayOfWeek: 5, endDate: '2026-12-18',
        });
    });
    it('последняя строка серии — дальше ничего', () => {
        expect(nextDates(series({ recurringEndDate: '2026-11-12' }))).toEqual([]);
    });
});

/** «Закончить серию»: этот платёж последний — PUT со scope=FOLLOWING и концом серии на его дату (п. 18). */
describe('endSeriesDto', () => {
    it('конец серии — дата строки; число и месяц — правила, не строки', () => {
        const dto = endSeriesDto(series({ date: '2027-02-28', recurringDayOfMonth: 31, mandatory: true }));
        expect(dto.recurring).toEqual({ frequency: 'MONTHLY', dayOfMonth: 31, monthOfYear: null, endDate: '2027-02-28' });
        expect(dto).toMatchObject({ date: '2027-02-28', categoryId: 'c', type: 'EXPENSE', plannedAmount: 25000, priority: 'HIGH', mandatory: true });
    });
    it('строка сдвинута «Только этот» раньше числа правила — конец на число правила: иначе перестройка не оставит строки', () => {
        expect(endSeriesDto(series({ date: '2026-11-10' })).recurring?.endDate).toBe('2026-11-12');
        expect(endSeriesDto(series({ date: '2026-11-20' })).recurring?.endDate).toBe('2026-11-20');
        expect(endSeriesDto(series({ recurringFrequency: 'YEARLY', recurringMonthOfYear: 4, date: '2026-03-01' })).recurring?.endDate)
            .toBe('2026-04-12');
    });
    it('строка перенесена в соседний месяц — конец по дате правила, которую отдаёт бэк (П4)', () => {
        // Февральский платёж перенесён на 2 марта: мартовский после «последнего» не встаёт.
        expect(endSeriesDto(series({ date: '2026-03-02', ruleDate: '2026-02-12' })).recurring?.endDate).toBe('2026-03-02');
        // Мартовский перенесён на 27 февраля: конец 12 марта, иначе пропадёт сам перенесённый платёж.
        expect(endSeriesDto(series({ date: '2026-02-27', ruleDate: '2026-03-12' })).recurring?.endDate).toBe('2026-03-12');
    });
});

/** «Ещё раз сегодня» (п. 17, ANO-254): поля образца сегодняшним числом, без связи с бронью. */
describe('duplicateOf', () => {
    it('сумма, категория, название, вид, тип — как у образца; дата — сегодня', () => {
        expect(duplicateOf(fact({ date: '2026-11-05', rawInput: '1000+240', parentEventId: 'bron' }), '2026-11-21')).toEqual({
            date: '2026-11-21', categoryId: 'c', type: 'EXPENSE', factAmount: 1240, description: 'Пятёрочка',
            priority: 'MEDIUM', rawInput: '1000+240',
        });
    });
    it('связь с планом не копируется — к ожиданию запись встанет по правилу сервера', () => {
        expect(duplicateOf(fact({ parentEventId: 'bron' }), '2026-11-21')).not.toHaveProperty('parentEventId');
    });
    it('«в кредит» переносится (срез 4, п. 17); без отметки — не шлётся', () => {
        expect(duplicateOf(fact({ onCredit: true }), '2026-11-21').onCredit).toBe(true);
        expect(duplicateOf(fact(), '2026-11-21').onCredit).toBeUndefined();
    });
});

/** Правка записи (п. 2, ANO-253): дата, категория и вид — тем же PATCH. */
describe('factEditPatch', () => {
    const form = { amount: 1300, description: 'Пятёрочка', rawInput: undefined, date: '2026-11-10', categoryId: 'cafe', kind: 'LOW' as const };
    it('дата, категория, вид и сумма уходят в запрос', () => {
        expect(factEditPatch(fact(), form)).toEqual({
            factAmount: 1300, description: 'Пятёрочка', rawInput: undefined, date: '2026-11-10', categoryId: 'cafe', priority: 'LOW',
        });
    });
    it('категория та же — не шлётся: у записи к брони сервер отверг бы и её', () => {
        expect(factEditPatch(fact(), { ...form, categoryId: 'c' }).categoryId).toBeUndefined();
    });
    it('пустое название — без изменений, как раньше', () => {
        expect(factEditPatch(fact(), { ...form, description: '' }).description).toBeUndefined();
    });
    it('«в кредит» (срез 4, п. 18): снятая и поставленная отметка уходят, не предложенная — нет', () => {
        expect(factEditPatch(fact(), { ...form, onCredit: false }).onCredit).toBe(false);
        expect(factEditPatch(fact(), { ...form, onCredit: true }).onCredit).toBe(true);
        expect(factEditPatch(fact(), form).onCredit).toBeUndefined();
    });
    it('перевод: комментарий обрезается, очистка шлёт пустую строку, без перемен поле не шлётся', () => {
        const legacy = fact({ type: 'FUND_TRANSFER', description: 'В копилку: Отпуск' });
        expect(factEditPatch(legacy, { ...form, description: '' }).description).toBe('');
        expect(factEditPatch(legacy, { ...form, description: ' с премии ' }).description).toBe('с премии');
        const noted = fact({ type: 'FUND_TRANSFER', description: 'с премии' });
        expect(factEditPatch(noted, { ...form, description: 'с премии' }).description).toBeUndefined();
    });
});

describe('transferComment', () => {
    it('не скрывает пользовательский или исторический текст с префиксом «В копилку:»', () => {
        expect(transferComment(fact({ type: 'FUND_TRANSFER', description: 'В копилку: подарок' }))).toBe('В копилку: подарок');
        expect(transferComment(fact({ type: 'FUND_TRANSFER', description: ' с премии ' }))).toBe('с премии');
        expect(transferComment(fact({ type: 'FUND_TRANSFER', description: null }))).toBe('');
    });
});

/** У записи к брони и у перевода в копилку категория не правится (п. 2) — форма её не предлагает. */
describe('categoryLocked', () => {
    it('запись к брони — заперта, к ожиданию — нет, без плана — нет', () => {
        expect(categoryLocked(fact({ parentEventId: 'p', parentPlanPriority: 'HIGH' }))).toBe(true);
        expect(categoryLocked(fact({ parentEventId: 'p', parentPlanPriority: 'LOW' }))).toBe(true);
        expect(categoryLocked(fact({ parentEventId: 'p', parentPlanPriority: 'MEDIUM' }))).toBe(false);
        expect(categoryLocked(fact())).toBe(false);
    });
    it('перевод в копилку — заперт и у записи, и у плана', () => {
        expect(categoryLocked(fact({ type: 'FUND_TRANSFER' }))).toBe(true);
        expect(categoryLocked(ev({ type: 'FUND_TRANSFER' }))).toBe(true);
    });
    it('план — не заперт', () => {
        expect(categoryLocked(ev({}))).toBe(false);
    });
});

/** Правка плана (п. 16): PUT со своим scope; у серии — повтор, число из даты, если дату сменили. */
describe('planEditDto', () => {
    const form = {
        date: '2026-11-12', categoryId: 'c', type: 'EXPENSE' as const, amount: 26000, kind: 'HIGH' as const,
        description: 'Аренда', rawInput: undefined, fundId: undefined, endDate: null, scope: 'FOLLOWING' as const,
    };
    it('поля формы уходят в запрос', () => {
        expect(planEditDto(ev({ mandatory: true }), { ...form, scope: 'THIS' })).toEqual({
            date: '2026-11-12', categoryId: 'c', type: 'EXPENSE', plannedAmount: 26000, priority: 'HIGH', mandatory: true,
            description: 'Аренда', rawInput: undefined, targetFundId: undefined, recurring: undefined,
        });
    });
    it('«Только этот» — без повтора: серия не меняется', () => {
        expect(planEditDto(series(), { ...form, scope: 'THIS', date: '2026-11-15' }).recurring).toBeUndefined();
    });
    it('«Этот и дальше» с новой датой — число серии из даты', () => {
        expect(planEditDto(series(), { ...form, date: '2026-11-15' }).recurring)
            .toEqual({ frequency: 'MONTHLY', dayOfMonth: 15, monthOfYear: null, endDate: null });
    });
    it('дата не менялась — число правила: строка 28 февр. серии 31-го не переводит серию на 28-е', () => {
        expect(planEditDto(series({ date: '2027-02-28', recurringDayOfMonth: 31 }), { ...form, date: '2027-02-28', scope: 'ALL' }).recurring?.dayOfMonth)
            .toBe(31);
    });
    it('неделя — при смене даты обновляет dayOfWeek, без смены держит день недели правила', () => {
        const w = series({
            date: '2026-12-16', recurringFrequency: 'WEEKLY', recurringDayOfMonth: 4, recurringDayOfWeek: 5,
            recurringStartDate: '2026-12-04',
        });
        expect(planEditDto(w, { ...form, date: '2026-12-16', scope: 'FOLLOWING' }).recurring).toEqual({
            frequency: 'WEEKLY', dayOfMonth: 4, monthOfYear: null, dayOfWeek: 5, endDate: null,
        });
        // Смена даты на понедельник 2026-12-14 -> dayOfWeek = 1
        expect(planEditDto(w, { ...form, date: '2026-12-14', scope: 'FOLLOWING' }).recurring).toEqual({
            frequency: 'WEEKLY', dayOfMonth: 14, monthOfYear: null, dayOfWeek: 1, endDate: null,
        });
    });
    it('год — месяц из даты; конец серии — из формы', () => {
        expect(planEditDto(series({ recurringFrequency: 'YEARLY', recurringMonthOfYear: 11 }),
            { ...form, date: '2026-12-01', endDate: '2030-12-01', scope: 'ALL' }).recurring)
            .toEqual({ frequency: 'YEARLY', dayOfMonth: 1, monthOfYear: 12, endDate: '2030-12-01' });
    });
    it('копилка — только у перевода: у расхода её нет и с формой', () => {
        expect(planEditDto(ev({}), { ...form, fundId: 'f', scope: 'THIS' }).targetFundId).toBeUndefined();
    });
    it('перевод — копилка из формы, тип прежний, пробелы комментария обрезаются', () => {
        expect(planEditDto(ev({ type: 'FUND_TRANSFER' }), { ...form, type: 'EXPENSE', fundId: 'f', description: '  на билеты  ', scope: 'THIS' }))
            .toMatchObject({ type: 'FUND_TRANSFER', targetFundId: 'f', description: 'на билеты' });
        expect(planEditDto(ev({ type: 'FUND_TRANSFER' }), { ...form, type: 'EXPENSE', fundId: 'f', description: '   ', scope: 'THIS' }).description)
            .toBeUndefined();
    });
});

/** Чипы категорий у правки (п. 16). */
describe('editChips', () => {
    const c = (id: string, transfer = false) => ({ id, name: id, transfer });
    const chips = () => ({ top: [c('c'), c('cafe'), c('savings', true)], rest: [c('zoo')] });
    it('расход переводом не становится: «Накопления» среди чипов нет', () => {
        expect(editChips(chips(), fact(), 'EXPENSE', true)).toEqual({ top: [c('c'), c('cafe')], rest: [c('zoo')] });
    });
    it('перевод остаётся переводом: только «Накопление»', () => {
        expect(editChips(chips(), fact({ type: 'FUND_TRANSFER', categoryId: 'savings' }), 'EXPENSE', true))
            .toEqual({ top: [c('savings', true)], rest: [] });
    });
    it('категория строки в архиве — в списке с пометкой; пока категории не пришли — нет', () => {
        const e = fact({ categoryId: 'old', categoryName: 'Старое' });
        expect(editChips(chips(), e, 'EXPENSE', true).rest).toContainEqual({ id: 'old', name: 'Старое (в архиве)', transfer: false });
        expect(editChips(chips(), e, 'EXPENSE', false).rest).not.toContainEqual(expect.objectContaining({ id: 'old' }));
    });
    it('имя уже с пометкой — бэк поставил, когда его взяла живая (ANO-268): второй не дописываем', () => {
        const e = fact({ categoryId: 'old', categoryName: 'Кафе (в архиве)' });
        expect(editChips(chips(), e, 'EXPENSE', true).rest).toContainEqual({ id: 'old', name: 'Кафе (в архиве)', transfer: false });
    });
    it('сменил тип плана — архивная категория прежнего типа не предлагается', () => {
        expect(editChips(chips(), ev({ categoryId: 'old' }), 'INCOME', true).rest).not.toContainEqual(expect.objectContaining({ id: 'old' }));
    });
    it('запись к брони — на виду только её категория, без «ещё»', () => {
        expect(editChips(chips(), fact({ parentEventId: 'p', parentPlanPriority: 'HIGH', categoryId: 'zoo' }), 'EXPENSE', true))
            .toEqual({ top: [c('zoo')], rest: [] });
    });
});

describe('withCurrent', () => {
    it('копилки строки нет в списке — она добавляется; есть — список как был', () => {
        const all = [{ id: 'a' }, { id: 'reached' }];
        expect(withCurrent([{ id: 'a' }], all, 'reached')).toEqual([{ id: 'a' }, { id: 'reached' }]);
        expect(withCurrent([{ id: 'a' }], all, 'a')).toEqual([{ id: 'a' }]);
        expect(withCurrent([{ id: 'a' }], all, undefined)).toEqual([{ id: 'a' }]);
    });
});

/** Строка карточки о том, что случилось с записью (S3-E2a). Про «Свободно» — нет: оно зависит от даты и сверки. */
describe('factNote', () => {
    it('к ожиданию, по брони, к хотелке — по виду плана', () => {
        expect(factNote(fact({ parentEventId: 'p', parentPlanPriority: 'MEDIUM', parentPlanDescription: 'Продукты' })))
            .toBe('Встала к ожиданию «Продукты».');
        expect(factNote(fact({ parentEventId: 'p', parentPlanPriority: 'HIGH', parentPlanDescription: 'Аренда' }))).toBe('По брони «Аренда».');
        expect(factNote(fact({ parentEventId: 'p', parentPlanPriority: 'LOW', parentPlanDescription: 'Наушники' }))).toBe('К хотелке «Наушники».');
    });
    it('без плана — «В плане этого не было.», как строка формы', () => {
        expect(factNote(fact())).toBe('В плане этого не было.');
    });
    it('у перевода и у плана — нет', () => {
        expect(factNote(fact({ type: 'FUND_TRANSFER' }))).toBeNull();
        expect(factNote(ev({}))).toBeNull();
    });
});

/** Как строка названа в журнале (был getDisplayName в pages/Budget.tsx). */
describe('eventName', () => {
    it('перевод — копилкой; иначе название, выражение суммы, категория', () => {
        expect(eventName(fact({ type: 'FUND_TRANSFER', targetFundName: 'Отпуск' }))).toBe('Отпуск');
        expect(eventName(fact({ type: 'FUND_TRANSFER' }))).toBe('Копилка');
        expect(eventName(fact({ description: null, rawInput: '1000+240' }))).toBe('1000+240');
        expect(eventName(fact({ description: null }))).toBe('Продукты');
    });
});

describe('dayLabel', () => {
    it('сегодня, вчера, другой день; другой год — с годом', () => {
        expect(dayLabel('2026-11-12', '2026-11-12')).toBe('сегодня, 12 нояб.');
        expect(dayLabel('2026-11-11', '2026-11-12')).toBe('вчера, 11 нояб.');
        expect(dayLabel('2026-11-01', '2026-11-12')).toBe('1 нояб.');
        expect(dayLabel('2025-12-31', '2026-01-01')).toBe('вчера, 31 дек. 2025');
    });
});

/** Решение 73, пп. 11, 12: запись по брони ведёт в карточку брони; у брони — сколько к ней записано. */
describe('opensPlan, paidNote', () => {
    it('в карточку брони ведёт только запись по брони', () => {
        expect(opensPlan(fact({ parentEventId: 'p', parentPlanPriority: 'HIGH' }))).toBe(true);
        expect(opensPlan(fact({ parentEventId: 'p', parentPlanPriority: 'MEDIUM' }))).toBe(false);
        expect(opensPlan(fact({ parentEventId: null, parentPlanPriority: 'HIGH' }))).toBe(false);
        expect(opensPlan(ev({ parentEventId: 'p', parentPlanPriority: 'HIGH' }))).toBe(false);
    });
    it('«оплачено 23 600» — у брони с записями; доход — «получено»; без записей и не у брони — ничего', () => {
        const sp = (s: string | null) => s?.replace(/\s/g, ' ');
        expect(sp(paidNote(ev({ linkedFactsAmount: 23600 })))).toBe('оплачено 23 600');
        expect(sp(paidNote(ev({ linkedFactsAmount: 80000, type: 'INCOME' })))).toBe('получено 80 000');
        expect(paidNote(ev({ linkedFactsAmount: null }))).toBeNull();
        expect(paidNote(ev({ linkedFactsAmount: 0 }))).toBeNull();
        expect(paidNote(ev({ linkedFactsAmount: 900, priority: 'MEDIUM' }))).toBeNull();
        expect(paidNote(fact({ priority: 'HIGH', linkedFactsAmount: 900 }))).toBeNull();
    });
});

describe('planWindow (решение 73, п. 11)', () => {
    it('год до записи и год после — через границы месяцев и года', () => {
        expect(planWindow(fact({ date: '2026-11-02' }))).toEqual({ from: '2025-11-01', to: '2027-11-03' });
        expect(planWindow(fact({ date: '2026-01-31' }))).toEqual({ from: '2025-01-30', to: '2027-02-01' });
    });
});

describe('deleteRecurringCopy', () => {
    it('называет фактически удаляемые открытые планы, предупреждает про прошлые открытые у ALL и сохранение записанных платежей', () => {
        const copy = deleteRecurringCopy(series({ date: '2026-11-12', recurringStartDate: '2026-03-12' }), false);
        expect(copy.title).toBe('Что удалить из серии?');
        expect(copy.scopeNote).toBeNull();
        expect(copy.options.map(o => o.value)).toEqual(['THIS', 'FOLLOWING', 'ALL']);
        expect(copy.options[0].label).toContain('12 нояб.');
        expect(copy.options[0].disabled).toBe(false);
        expect(copy.options[1].detail).toContain('12 нояб.');
        expect(copy.options[1].detail).toContain('Более ранние открытые планы останутся');
        expect(copy.options[2].detail).toContain('прошлые без оплаты');
        expect(copy.preservedNote).toContain('Уже записанные платежи сохранятся');
        expect(copy.preservedNote).not.toMatch(/исполненн|правил|событ/i);
    });

    it('при открытии из формы правки объясняет независимость области удаления от «Изменить»', () => {
        const copy = deleteRecurringCopy(series(), true);
        expect(copy.scopeNote).toContain('отдельно');
        expect(copy.scopeNote).toContain('Изменить');
    });

    it('при частичной оплате блокирует THIS и объясняет снятие открытого остатка при FOLLOWING', () => {
        const copy = deleteRecurringCopy(series({ linkedFactsCount: 1, linkedFactsAmount: 5000 }), false);
        expect(copy.options[0].disabled).toBe(true);
        expect(copy.options[0].detail).toContain('уже есть записанная оплата');
        expect(copy.options[1].detail).toContain('открытый остаток плана');
        expect(copy.preservedNote).toContain('Уже записанные платежи сохранятся');
    });

    it('у перевода в копилку и у дохода называет свои записанные операции и остаток копилки', () => {
        const transfer = deleteRecurringCopy(series({ type: 'FUND_TRANSFER' }), false);
        expect(transfer.preservedNote).toContain('переводы в копилку и её остаток сохранятся');
        const income = deleteRecurringCopy(series({ type: 'INCOME' }), false);
        expect(income.preservedNote).toContain('поступления сохранятся');
    });
});

describe('planDeleteConflict', () => {
    it('409 на плане объясняет записанную оплату; на записи и других статусах — null', () => {
        expect(planDeleteConflict({ status: 409 }, ev({}))).toContain('уже есть записанная оплата');
        expect(planDeleteConflict({ status: 409 }, fact({}))).toBeNull();
        expect(planDeleteConflict({ status: 500 }, ev({}))).toBeNull();
    });
});

/** П3 спринта 9, решение 83: привязка записи к брони из карточки потом — тем же правилом сходства, у сервера. */
describe('бронь в карточке записи', () => {
    const fact = ev({
        eventKind: 'FACT', factAmount: 40_000, plannedAmount: null, priority: 'HIGH', description: 'аренда', date: '2026-11-20',
    });
    it('запись расхода без брони — спрашивает сервер её полями; у ожидания — тоже', () => {
        expect(cardBookingQuery(fact)).toEqual({ categoryId: 'c', date: '2026-11-20', type: 'EXPENSE', amount: 40_000, description: 'аренда' });
        expect(cardBookingQuery({ ...fact, description: null })).toEqual({ categoryId: 'c', date: '2026-11-20', type: 'EXPENSE', amount: 40_000 });
        expect(cardBookingQuery({ ...fact, parentEventId: 'p', parentPlanPriority: 'MEDIUM' })).not.toBeNull();
    });
    it('у брони, хотелки, плана, дохода, перевода и «частями» — не спрашивает', () => {
        for (const over of [{ parentEventId: 'p', parentPlanPriority: 'HIGH' as const }, { parentEventId: 'p', parentPlanPriority: 'LOW' as const },
            { eventKind: 'PLAN' as const }, { type: 'INCOME' as const }, { type: 'FUND_TRANSFER' as const }, { onCredit: true }]) {
            expect(cardBookingQuery({ ...fact, ...over })).toBeNull();
        }
    });
    it('строка — вопрос с датой брони', () => {
        expect(bookingCardAsk({ id: 'b', name: 'Аренда', date: '2026-11-25', plannedAmount: 40_000, recorded: 0 }))
            .toBe('Это оплата брони «Аренда», 25 нояб.?');
    });
});
