import { describe, expect, it } from 'vitest';
import type { AnalyticsReport, CategoryPlanFact, FinancialEvent, MultiMonthReport } from '../types/api';
import {
    closePlanHints, hintLine, planHints, planHintsClosed, putShifts, putWrite, roundUsual, seriesFrom, shownHints, usualNote, usualOf,
    type PlanHint,
} from './planHints';
import { trajectoryShift } from './quickAdd';

/**
 * Подсказка к плану и «обычно ~» (П8 спринта 9, спека `2026-12-18-p8-totals-design.md`, 3.2, 3.3, раздел 9). Числа —
 * пример спеки: Продукты июль 17 000, август 16 900, сентябрь 17 200 — обычно 17 033; план по 3 500 в неделю, около
 * 15 200 в месяц; октябрь 17 300 при плане 14 000 (четыре понедельника) → «Поставить 3 900». Покупки без плана — 2 000,
 * 2 200, 1 800 → обычно 2 000. Транспорт — каждый месяц 3 000, обычно 2 500, октябрь 2 400.
 */

const fmt = (n: number) => n.toLocaleString('ru-RU').replace(/\s/g, ' ');

let n = 0;
const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: `e${++n}`, date: '2026-10-10', categoryId: 'c-food', categoryName: 'Продукты', type: 'EXPENSE',
    plannedAmount: null, factAmount: null, status: 'EXECUTED', priority: 'MEDIUM', description: null, rawInput: null,
    createdAt: '2026-10-01T10:00:00', eventKind: 'FACT', parentEventId: null, linkedFactsCount: 0, linkedFactsAmount: null,
    parentPlanDescription: null, ...over,
});
const weekRow = (date: string, over: Partial<FinancialEvent> = {}) => ev({
    eventKind: 'PLAN', status: 'PLANNED', date, plannedAmount: 3500, recurringRuleId: 'r-food', recurringFrequency: 'WEEKLY', ...over,
});
const transportRow = (date: string, over: Partial<FinancialEvent> = {}) => ev({
    eventKind: 'PLAN', status: 'PLANNED', date, categoryId: 'c-car', categoryName: 'Транспорт', plannedAmount: 3000,
    recurringRuleId: 'r-car', recurringFrequency: 'MONTHLY', ...over,
});
const row = (over: Partial<CategoryPlanFact>): CategoryPlanFact => ({
    categoryName: 'Продукты', type: 'EXPENSE', planned: 0, fact: 0, delta: 0, priority: 'MEDIUM', ...over,
});
const report = (categories: CategoryPlanFact[], firstRowDate: string | null = '2026-07-01'): AnalyticsReport => ({
    planFact: { categories, totalPlannedIncome: 0, totalFactIncome: 0, totalPlannedExpense: 0, totalFactExpense: 0 },
    priorityBreakdown: { highPlanned: 0, highFact: 0, mediumPlanned: 0, mediumFact: 0, lowPlanned: 0, lowFact: 0, totalIncomeFact: 0 },
    creditPurchases: [], firstRowDate,
});
const multi = (cats: Record<string, (number | null)[]>): MultiMonthReport => ({
    months: ['2026-07', '2026-08', '2026-09'],
    rows: Object.entries(cats).map(([label, v]) => ({
        type: 'CATEGORY' as const, label, categoryType: 'EXPENSE' as const,
        values: ['2026-07', '2026-08', '2026-09'].map((month, i) => ({ month, planned: 0, actual: v[i] })),
    })),
});

const TODAY = '2026-11-16'; // понедельник
const FOOD_OCT = ['2026-10-05', '2026-10-12', '2026-10-19', '2026-10-26'].map(d => weekRow(d));
const FOOD_AHEAD = ['2026-11-02', '2026-11-09', '2026-11-16', '2026-11-23', '2026-11-30'].map(d => weekRow(d));
const BASE = {
    month: '2026-10', today: TODAY,
    report: report([
        row({ planned: 14000, fact: 17300 }),
        row({ categoryName: 'Покупки', fact: 1900 }),
        row({ categoryName: 'Транспорт', planned: 3000, fact: 2400 }),
    ]),
    events: [
        ...FOOD_OCT, ev({ factAmount: 17300 }),
        ev({ categoryId: 'c-buy', categoryName: 'Покупки', factAmount: 1900, description: 'Ozon' }),
        transportRow('2026-10-05'), ev({ categoryId: 'c-car', categoryName: 'Транспорт', factAmount: 2400 }),
    ],
    ahead: [...FOOD_AHEAD, transportRow('2026-11-05'), transportRow('2026-12-05')],
    multi: multi({ Продукты: [17000, 16900, 17200], Покупки: [2000, 2200, 1800], Транспорт: [2500, 2500, 2500] }),
};
const names = (hs: PlanHint[]) => hs.map(h => h.category);
const only = (category: string, p: Partial<typeof BASE> = {}) => planHints({ ...BASE, ...p }).filter(h => h.category === category);

describe('planHints — пример спеки (3.2)', () => {
    const hints = planHints(BASE);

    it('три подсказки, сверху — большее расхождение в месяц: Покупки, Продукты, Транспорт (раздел 10)', () => {
        expect(names(hints)).toEqual(['Покупки', 'Продукты', 'Транспорт']);
    });

    it('серия недельная: правка с ближайшей строки от сегодня, сумма — обычно × 12 / 52 до сотен', () => {
        const food = hints[1];
        expect(food.row?.date).toBe('2026-11-16');
        expect(food.current).toBe(3500);
        expect(food.amount).toBe(3900);
        expect(food.usual.months.map(m => m.amount)).toEqual([17000, 16900, 17200]);
        expect(hintLine(food, fmt)).toEqual({ note: 'обычно ~3 900 в неделю, по плану 3 500', button: 'Поставить 3 900' });
    });

    it('серия ежемесячная — вниз: сумма как есть, строка — следующая впереди', () => {
        const car = hints[2];
        expect(car.row?.date).toBe('2026-12-05');
        expect(car.amount).toBe(2500);
        expect(hintLine(car, fmt)).toEqual({ note: 'обычно ~2 500, по плану 3 000', button: 'Поставить 2 500' });
    });

    it('без плана — «Поставить в план», категория — из записей месяца', () => {
        const buy = hints[0];
        expect(buy.row).toBeNull();
        expect(buy.categoryId).toBe('c-buy');
        expect(buy.amount).toBe(2000);
        expect(hintLine(buy, fmt)).toEqual({ note: 'без плана, обычно ~2 000', button: 'Поставить в план' });
    });
});

describe('planHints — каждое условие (раздел 9)', () => {
    it('вид категории: бронь и хотелка — никогда', () => {
        for (const priority of ['HIGH', 'LOW'] as const) {
            const r = report([row({ planned: 14000, fact: 17300, priority }), row({ categoryName: 'Покупки', fact: 1900, priority })]);
            expect(planHints({ ...BASE, report: r })).toEqual([]);
        }
    });

    it('строки двух серий или разовая строка в месяце — подсказки нет', () => {
        expect(only('Продукты', { events: [...BASE.events, ev({ eventKind: 'PLAN', status: 'PLANNED', date: '2026-10-20', plannedAmount: 500 })] })).toEqual([]);
        expect(only('Продукты', { events: [...BASE.events, weekRow('2026-10-07', { recurringRuleId: 'r-other' })] })).toEqual([]);
        // серия — бронью в категории-ожидании: это не ожидание
        expect(only('Продукты', { events: [...BASE.events.filter(e => e.recurringRuleId !== 'r-food'), ...FOOD_OCT.map(e => ({ ...e, priority: 'HIGH' as const }))] })).toEqual([]);
    });

    it('серию после месяца переделали в бронь или хотелку — строку впереди не правим (ревью #310)', () => {
        for (const priority of ['HIGH', 'LOW'] as const) {
            expect(only('Продукты', { ahead: BASE.ahead.map(e => (e.recurringRuleId === 'r-food' ? { ...e, priority } : e)) })).toEqual([]);
        }
    });

    it('у серии впереди нет строки — подсказки нет, и «без плана» тоже нет', () => {
        expect(only('Продукты', { ahead: BASE.ahead.filter(e => e.recurringRuleId !== 'r-food' || e.date! < TODAY) })).toEqual([]);
    });

    it('серия раз в год и сумма строки 0 — подсказки нет', () => {
        const yearly = BASE.events.map(e => (e.recurringRuleId === 'r-car' ? { ...e, recurringFrequency: 'YEARLY' as const } : e));
        expect(only('Транспорт', { events: yearly })).toEqual([]);
        expect(only('Продукты', { ahead: BASE.ahead.map(e => (e.date === TODAY ? { ...e, plannedAmount: 0 } : e)) })).toEqual([]);
    });

    it('порог 10 % у «обычно»: 9,7 % — нет, 10,3 % — есть', () => {
        const car = (usual: number, fact: number) => only('Транспорт', {
            report: report([row({ categoryName: 'Транспорт', planned: 3000, fact })]),
            multi: multi({ Транспорт: [usual, usual, usual] }),
        });
        expect(car(3290, 3600)).toEqual([]);
        expect(car(3310, 3600)).toHaveLength(1);
        expect(car(2710, 2400)).toEqual([]);
        expect(car(2690, 2400)).toHaveLength(1);
    });

    it('месяц расходится со своим планом больше чем на 10 % — и в ту же сторону', () => {
        const car = (fact: number) => only('Транспорт', { report: report([row({ categoryName: 'Транспорт', planned: 3000, fact })]) });
        expect(car(2400)).toHaveLength(1);
        expect(car(2750)).toEqual([]);   // 8,3 % вниз
        expect(car(3600)).toEqual([]);   // вверх, а «обычно» — вниз
    });

    it('без плана — записи в каждом из трёх месяцев окна и в самом месяце; план впереди — нет подсказки', () => {
        expect(only('Покупки', { multi: multi({ Покупки: [2000, null, 1800] }) })).toEqual([]);
        expect(only('Покупки', { report: report([row({ categoryName: 'Покупки', fact: 0 })]) })).toEqual([]);
        expect(only('Покупки', { ahead: [...BASE.ahead, ev({ eventKind: 'PLAN', categoryName: 'Покупки', date: '2027-03-01', plannedAmount: 900 })] })).toEqual([]);
        expect(only('Покупки', { ahead: [...BASE.ahead, ev({ eventKind: 'PLAN', categoryName: 'Покупки', date: '2026-11-02', plannedAmount: 900 })] })).toHaveLength(1);
    });

    it('история: первая строка не позже 1-го числа окна (у октября — 1 июля)', () => {
        expect(planHints({ ...BASE, report: { ...BASE.report, firstRowDate: '2026-07-02' } })).toEqual([]);
        expect(planHints({ ...BASE, report: { ...BASE.report, firstRowDate: null } })).toEqual([]);
        expect(planHints({ ...BASE, report: { ...BASE.report, firstRowDate: '2026-07-01' } })).toHaveLength(3);
    });

    it('только последний прошедший месяц: у сентября и в декабре — нет', () => {
        expect(planHints({ ...BASE, month: '2026-09' })).toEqual([]);
        expect(planHints({ ...BASE, today: '2026-12-01' })).toEqual([]);
        expect(planHints({ ...BASE, today: '2026-11-01' })).not.toEqual([]);
    });

    it('предложение совпало с планом после округления — подсказки нет', () => {
        expect(only('Транспорт', {
            report: report([row({ categoryName: 'Транспорт', planned: 100, fact: 125 })]),
            ahead: [transportRow('2026-12-05', { plannedAmount: 100 })], events: [transportRow('2026-10-05', { plannedAmount: 100 })],
            multi: multi({ Транспорт: [114, 114, 114] }),
        })).toEqual([]);
    });
});

describe('округление и «обычно» (раздел 2, 3.3)', () => {
    it('ниже 10 000 — до сотен, выше — до 500', () => {
        expect([3931, 9949, 9950, 12240, 12260, 17033].map(roundUsual)).toEqual([3900, 9900, 10000, 12000, 12500, 17000]);
    });

    it('окно — три полных месяца до просматриваемого, месяц без записей — ноль', () => {
        expect(usualOf({ month: '2026-10', firstRowDate: '2026-07-01', multi: multi({ Здоровье: [null, 1500, 3600] }), category: 'Здоровье' }))
            .toEqual({ avg: 1700, months: [{ month: '2026-07', amount: 0 }, { month: '2026-08', amount: 1500 }, { month: '2026-09', amount: 3600 }] });
    });

    it('в пояснении — только при записях хотя бы в двух месяцах из трёх и при истории', () => {
        const note = (v: (number | null)[], first = '2026-06-10') => usualNote({ month: '2026-10', firstRowDate: first, multi: multi({ Кафе: v }), category: 'Кафе' });
        expect(note([null, 1500, 3600])).toBe(1700);
        expect(note([null, null, 3600])).toBeNull();
        expect(note([2000, 2400, 2800], '2026-07-15')).toBeNull();
        expect(note([2000, 2400, 2800])).toBe(2400);
    });
});

describe('порядок и «и ещё N» (3.2)', () => {
    const h = (category: string, gap: number) => ({ category, gap }) as PlanHint;

    it('видно три, остальные — одной строкой', () => {
        expect(shownHints([h('А', 4), h('Б', 3), h('В', 2)]).more).toBeNull();
        expect(shownHints([h('А', 4), h('Б', 3), h('В', 2), h('Кафе и доставка', 1)]).more).toBe('и ещё одна — Кафе и доставка');
        const five = shownHints([h('А', 5), h('Б', 4), h('В', 3), h('Кафе', 2), h('Здоровье', 1)]);
        expect(five.shown.map(x => x.category)).toEqual(['А', 'Б', 'В']);
        expect(five.more).toBe('и ещё 2 — Кафе, Здоровье');
    });

    it('«Кафе» встаёт третьей, Транспорт сворачивается в «и ещё одна»', () => {
        const cafe = { ...BASE, report: report([...BASE.report.planFact.categories, row({ categoryName: 'Кафе', fact: 1650 })]),
            events: [...BASE.events, ev({ categoryId: 'c-cafe', categoryName: 'Кафе', factAmount: 1650 })],
            multi: multi({ Продукты: [17000, 16900, 17200], Покупки: [2000, 2200, 1800], Транспорт: [2500, 2500, 2500], Кафе: [1500, 1500, 1500] }) };
        expect(names(planHints(cafe))).toEqual(['Покупки', 'Продукты', 'Кафе', 'Транспорт']);
        expect(shownHints(planHints(cafe)).more).toBe('и ещё одна — Транспорт');
    });
});

describe('«Не сейчас» (3.2)', () => {
    it('пишет plan-YYYY-MM и убирает прежний; выключатель «Скрыть все» не трогает', () => {
        const s = closePlanHints({ off: true, closed: ['totals', 'plan-2026-09'] }, '2026-10');
        expect(s).toEqual({ off: true, closed: ['totals', 'plan-2026-10'] });
        expect(planHintsClosed(s, '2026-10')).toBe(true);
        expect(planHintsClosed(s, '2026-11')).toBe(false);
        expect(planHintsClosed({ off: true, closed: [] }, '2026-10')).toBe(false);
    });
});

describe('лист «Поставить»: что станет со «Свободно» (3.2, раздел 9)', () => {
    const food = planHints(BASE)[1];
    const buy = planHints(BASE)[0];

    it('серия: строки впереди до конца расчёта, по разнице сумм; прошедшие и после конца — не держатся', () => {
        expect(putShifts({ hint: food, amount: 3900, ahead: BASE.ahead, today: TODAY, horizonEnd: '2026-11-25' }))
            .toEqual([{ from: '2026-11-16', by: -400 }, { from: '2026-11-23', by: -400 }]);
    });

    it('строку с записью к ней или исполненную бэк не перестраивает — её сдвиг ноль', () => {
        const ahead = BASE.ahead.map(e => (e.date === '2026-11-16' ? { ...e, linkedFactsCount: 1, linkedFactsAmount: 1200 }
            : e.date === '2026-11-23' ? { ...e, status: 'EXECUTED' as const } : e));
        expect(putShifts({ hint: food, amount: 3900, ahead, today: TODAY, horizonEnd: '2026-11-30' })).toEqual([{ from: '2026-11-30', by: -400 }]);
    });

    it('«Свободно» — сдвиг самого низкого остатка, как у строки формы', () => {
        const trajectory = [{ date: '2026-11-16', balance: 30000 }, { date: '2026-11-20', balance: 22000 }, { date: '2026-11-25', balance: 21400 }];
        const shifts = putShifts({ hint: food, amount: 3900, ahead: BASE.ahead, today: TODAY, horizonEnd: '2026-11-25' });
        expect(trajectoryShift(trajectory, '2026-11-25', shifts)).toBe(-800);
    });

    it('без плана: новая серия с 1-го следующего месяца; после конца расчёта — сдвигов нет', () => {
        expect(putShifts({ hint: buy, amount: 2000, ahead: [], today: TODAY, horizonEnd: '2026-11-25' })).toEqual([]);
        expect(putShifts({ hint: buy, amount: 2000, ahead: [], today: TODAY, horizonEnd: '2027-01-10' }))
            .toEqual([{ from: '2026-12-01', by: -2000 }, { from: '2027-01-01', by: -2000 }]);
    });

    it('с какой строки: ближайшая от сегодня, прошедшие этого месяца не трогаем', () => {
        expect(seriesFrom(food, BASE.ahead, TODAY)).toEqual({ first: '2026-11-16', past: ['2026-11-02', '2026-11-09'] });
        expect(seriesFrom(buy, BASE.ahead, TODAY)).toEqual({ first: '2026-12-01', past: [] });
    });

    it('с какой строки: сегодняшняя с записью или исполненная — не первая, правка начнётся со следующей (ревью #310)', () => {
        const paid = BASE.ahead.map(e => (e.date === '2026-11-16' ? { ...e, linkedFactsCount: 1, linkedFactsAmount: 1200 }
            : e.date === '2026-11-23' ? { ...e, status: 'EXECUTED' as const } : e));
        expect(seriesFrom(food, paid, TODAY).first).toBe('2026-11-30');
    });
});

describe('лист «Поставить»: что пишет (3.2)', () => {
    const [buy, food] = planHints(BASE);

    it('серия — «Этот и дальше» с ближайшей строки: сумма новая, вид, описание и конец серии — как были', () => {
        const hint = { ...food, row: { ...food.row!, description: 'Перекрёсток', recurringEndDate: '2027-06-28' } };
        const w = putWrite(hint, 3900, '2026-11-16');
        expect(w.id).toBe(food.row!.id);
        expect(w.dto).toMatchObject({ date: '2026-11-16', categoryId: 'c-food', type: 'EXPENSE', plannedAmount: 3900, priority: 'MEDIUM',
            description: 'Перекрёсток', recurring: { frequency: 'WEEKLY', endDate: '2027-06-28' } });
    });

    it('без плана — новая ежемесячная серия ожидания с 1-го следующего месяца, бессрочно', () => {
        const w = putWrite(buy, 2000, seriesFrom(buy, BASE.ahead, TODAY).first);
        expect(w.id).toBeNull();
        expect(w.dto).toEqual({ date: '2026-12-01', categoryId: 'c-buy', type: 'EXPENSE', plannedAmount: 2000, priority: 'MEDIUM',
            recurring: { frequency: 'MONTHLY', dayOfMonth: 1, monthOfYear: null, endDate: null, startDate: '2026-12-01' } });
    });
});
