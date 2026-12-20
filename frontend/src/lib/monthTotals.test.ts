import { describe, expect, it } from 'vitest';
import type {
    Account, AnalyticsReport, BalanceCheckpoint, CategoryPlanFact, CategoryProgressBar, FinancialEvent, HintsSettings, TargetFund,
} from '../types/api';
import {
    aheadOfPlan, beyondCredit, beyondSaved, bookingsAhead, categoryWeeks, dayPoints, diffWord, endPhrase, inOutBars,
    incomeAhead, kindStrips, largest, monthBalances, monthTotals, namePairs, recordNames, sheetHead, sheetKind, summaryPhrases,
    totalsEmpty, totalsRows,
} from './monthTotals';
import { firstTotals } from './hints';

/** Суммы — с неразрывным пробелом (fmtNum): сравниваются как обычный. */
const plain = <T,>(x: T): T => (x === undefined ? x : JSON.parse(JSON.stringify(x).replace(/ /g, ' ')));

/** «Итоги месяца» (срез 5, пп. 5–14; решения 66, 67, 70, 71; доски S5-B1, S5-W1, S5-X1, S5-D1, S5-D2, S5-W2, S5-E2, S5-W4). */

let n = 0;
const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: `e${++n}`, date: '2026-10-10', categoryId: 'c-home', categoryName: 'Жильё и быт', type: 'EXPENSE',
    plannedAmount: null, factAmount: null, status: 'EXECUTED', priority: 'HIGH', description: null, rawInput: null,
    createdAt: '2026-10-01T10:00:00', eventKind: 'FACT', parentEventId: null, linkedFactsCount: 0, linkedFactsAmount: null,
    parentPlanDescription: null, ...over,
});
const plan = (over: Partial<FinancialEvent>) => ev({ eventKind: 'PLAN', status: 'PLANNED', ...over });
const row = (over: Partial<CategoryPlanFact>): CategoryPlanFact => ({
    categoryName: 'Жильё и быт', type: 'EXPENSE', planned: 0, fact: 0, delta: 0, priority: 'HIGH', ...over,
});
const report = (categories: CategoryPlanFact[], over: Partial<AnalyticsReport> = {}): AnalyticsReport => {
    const sum = (t: string, k: 'planned' | 'fact') => categories.filter(c => c.type === t).reduce((s, c) => s + c[k], 0);
    return {
        planFact: {
            categories,
            totalPlannedIncome: sum('INCOME', 'planned'), totalFactIncome: sum('INCOME', 'fact'),
            totalPlannedExpense: sum('EXPENSE', 'planned'), totalFactExpense: sum('EXPENSE', 'fact'),
        },
        priorityBreakdown: { highPlanned: 0, highFact: 0, mediumPlanned: 0, mediumFact: 0, lowPlanned: 0, lowFact: 0, totalIncomeFact: 0 },
        creditPurchases: [], firstRowDate: '2026-03-02', ...over,
    };
};

// Октябрь доски S5-B1: пришло 81 000 при плане 75 000, ушло 72 850 при 61 600, отложено 10 000 при 8 000.
const OCT = report([
    row({ categoryName: 'Зарплата', type: 'INCOME', planned: 75000, fact: 75000 }),
    row({ categoryName: 'Подработка', type: 'INCOME', fact: 6000 }),
    row({ categoryName: 'Жильё и быт', planned: 25000, fact: 28200 }),
    row({ categoryName: 'Продукты', planned: 15000, fact: 17300, priority: 'MEDIUM' }),
    row({ categoryName: 'Прочее', planned: 21600, fact: 27350, priority: 'MEDIUM' }),
    row({ categoryName: 'Накопление', type: 'FUND_TRANSFER', planned: 8000, fact: 10000 }),
]);

describe('итог тремя фразами (п. 5) и четвёртая — чем кончился месяц (п. 10, решение 71)', () => {
    it('пришло, ушло и отложено — из отчёта; отложено — строки перевода в копилку', () => {
        expect(plain(monthTotals(OCT))).toEqual({
            income: { fact: 81000, plan: 75000 }, out: { fact: 72850, plan: 61600 }, saved: { fact: 10000, plan: 8000 },
        });
    });

    it('ушло и отложено больше, чем пришло, — число пришло минус ушло минус отложено', () => {
        expect(plain(endPhrase(monthTotals(OCT), 'past'))).toEqual({ before: 'Ушло и отложено на', amount: 1850, after: 'больше, чем пришло.' });
    });

    it('пришло больше', () => {
        const t = { income: { fact: 90000, plan: 0 }, out: { fact: 60000, plan: 0 }, saved: { fact: 10000, plan: 0 } };
        expect(plain(endPhrase(t, 'past'))).toEqual({ before: 'Пришло на', amount: 20000, after: 'больше, чем ушло и отложено.' });
    });

    it('поровну — без числа; копейки не дают «на 0 ₽»', () => {
        const t = { income: { fact: 70000.1, plan: 0 }, out: { fact: 60000.05, plan: 0 }, saved: { fact: 10000.05, plan: 0 } };
        expect(plain(endPhrase(t, 'past'))).toEqual({ before: 'Пришло ровно столько, сколько ушло и отложено.', amount: null, after: '' });
    });

    it('у идущего и будущего месяца четвёртой фразы нет', () => {
        expect(plain(endPhrase(monthTotals(OCT), 'now'))).toBeNull();
        expect(plain(endPhrase(monthTotals(OCT), 'ahead'))).toBeNull();
    });

    it('прошедший месяц: «по плану», разница — только на 1440 (diff), без цвета', () => {
        const p = summaryPhrases(monthTotals(OCT), 'past', { incomeAhead: '', ahead: 0, bookings: '' });
        expect(plain(p.map(x => [x.lead, x.amount, x.tail, x.diff]))).toEqual([
            ['Пришло', 81000, 'по плану 75 000', '+6 000'],
            ['Ушло', 72850, 'по плану 61 600', '+11 250'],
            ['Отложено', 10000, 'по плану 8 000', '+2 000'],
        ]);
        // «Впереди по плану ещё» — только у идущего месяца (п. 7), даже если план не добран.
        for (const state of ['past', 'ahead'] as const) {
            expect(plain(summaryPhrases(monthTotals(OCT), state, { incomeAhead: '', ahead: 5000, bookings: 'Аренда — 3 окт.' })
                .map(x => x.lead))).not.toContain('Впереди по плану ещё');
        }
    });

    it('месяц идёт: «по плану на месяц», доходы впереди, «впереди по плану» с бронями; разницы нет', () => {
        const t = { income: { fact: 30000, plan: 75000 }, out: { fact: 7740, plan: 58100 }, saved: { fact: 0, plan: 0 } };
        const p = summaryPhrases(t, 'now', { incomeAhead: '45 000 — 25 нояб.', ahead: 50360, bookings: 'Аренда — сегодня, Связь — 15 нояб.' });
        expect(plain(p.map(x => [x.lead, x.amount, x.tail, x.diff]))).toEqual([
            ['Пришло', 30000, 'по плану 75 000; 45 000 — 25 нояб.', null],
            ['Ушло', 7740, 'по плану на месяц 58 100', null],
            ['Впереди по плану ещё', 50360, 'Аренда — сегодня, Связь — 15 нояб.', null],
        ]);
    });

    it('без плана — «без плана»; без дохода и отложенного — их фраз нет', () => {
        const t = { income: { fact: 0, plan: 0 }, out: { fact: 500, plan: 0 }, saved: { fact: 0, plan: 0 } };
        expect(plain(summaryPhrases(t, 'past', { incomeAhead: '', ahead: 0, bookings: '' }).map(x => [x.lead, x.tail, x.diff])))
            .toEqual([['Ушло', 'без плана', null]]);
    });

    it('разница: знак, «±0» у равных, копейки не округляются вверх', () => {
        expect(plain(diffWord(17300, 15000))).toBe('+2 300');
        expect(plain(diffWord(2400, 3000))).toBe('−600');
        expect(plain(diffWord(10000, 10000))).toBe('±0');
        expect(plain(diffWord(100, 0.01))).toBe('+99,99');
    });
});

describe('две полосы «пришло» и «ушло и отложено» на 1440 (решение 71)', () => {
    it('ушло и отложено больше — черта на конце «пришло», за чертой — разница', () => {
        const b = inOutBars(monthTotals(OCT));
        expect(plain(b.income)).toBe(100 * 81000 / 82850);
        expect(plain(b.out + b.saved)).toBeCloseTo(100);
        expect(plain(b.over)).toBe(1850);
    });

    it('пришло больше — «пришло» длиннее, за чертой ничего', () => {
        const b = inOutBars({ income: { fact: 100, plan: 0 }, out: { fact: 50, plan: 0 }, saved: { fact: 25, plan: 0 } });
        expect(plain([b.income, b.out, b.saved, b.over])).toEqual([100, 50, 25, null]);
    });
});

describe('«Куда ушло»: две полосы по виду (п. 5)', () => {
    it('вида без плана и записей нет; доли — от большего из итогов', () => {
        const s = kindStrips({ highPlanned: 36600, highFact: 39800, mediumPlanned: 21500, mediumFact: 29550, lowPlanned: 0, lowFact: 0, totalIncomeFact: 0 });
        expect(plain(s.kinds.map(k => k.kind))).toEqual(['bron', 'ozh']);
        expect(plain([s.plan, s.fact])).toEqual([58100, 69350]);
        expect(plain(s.kinds[0].factPct)).toBe(100 * 39800 / 69350);
        expect(plain(s.kinds[1].planPct)).toBe(100 * 21500 / 69350);
    });
});

describe('строки категорий (пп. 5, 7)', () => {
    const events = [
        plan({ categoryName: 'Жильё и быт', plannedAmount: 25000, description: 'Аренда', date: '2026-10-12', linkedFactsCount: 1, linkedFactsAmount: 25000 }),
        ev({ categoryName: 'Жильё и быт', factAmount: 25000, description: 'Аренда', date: '2026-10-12' }),
        ev({ categoryName: 'Жильё и быт', factAmount: 2100, description: 'Леруа', date: '2026-10-04' }),
        ev({ categoryName: 'Жильё и быт', factAmount: 1100, description: 'Фикс Прайс', date: '2026-10-19' }),
        ...['Пятёрочка', 'ВкусВилл', 'Перекрёсток', 'Лавка', 'Магнит', 'Ашан', 'Пятёрочка'].map((d, i) =>
            ev({ categoryName: 'Продукты', priority: 'MEDIUM', factAmount: 1000 + i, description: d, date: `2026-10-0${i + 1}` })),
        ev({ categoryName: 'Прочее', priority: 'MEDIUM', factAmount: 64000, description: 'Ноутбук', onCredit: true }),
        ev({ categoryName: 'Прочее', priority: 'MEDIUM', factAmount: 27350, description: 'Ozon' }),
        ev({ categoryName: 'Зарплата', type: 'INCOME', factAmount: 40000, date: '2026-10-10' }),
        ev({ categoryName: 'Зарплата', type: 'INCOME', factAmount: 35000, date: '2026-10-25' }),
    ];
    const credit = [{ description: 'Ноутбук', categoryName: 'Прочее', amount: 64000, date: '2026-10-07' }];
    const rows = totalsRows({ ...OCT, creditPurchases: credit }, events, 'EXPENSE', 'past', '2026-11-12', []);

    it('от большей суммы к меньшей, вид — из категории', () => {
        expect(plain(rows.map(r => [r.name, r.fact, r.priority]))).toEqual([
            ['Жильё и быт', 28200, 'HIGH'], ['Прочее', 27350, 'MEDIUM'], ['Продукты', 17300, 'MEDIUM'],
        ]);
    });

    it('прошедший месяц: план, разница со знаком и до пяти записей и «и ещё N»', () => {
        expect(plain(rows[0].note)).toBe('план 25 000 · +3 200 · Аренда · Леруа · Фикс Прайс');
        expect(plain(rows[2].note)).toBe('план 15 000 · +2 300 · Пятёрочка · ВкусВилл · Перекрёсток · Лавка · Магнит · и ещё 1');
    });

    it('покупка в кредит — не в записях строки, пометкой «и … частями — ниже»', () => {
        expect(plain(rows[1].note)).toBe('план 21 600 · +5 750 · Ozon · и 64 000 ₽ частями — ниже');
        expect(plain(rows[1].credit)).toBe(64000);
    });

    it('категория, где только покупка в кредит, — строкой с прочерком и пометкой (Т5; строки в отчёте у неё нет)', () => {
        const onlyCredit = [{ description: 'Пылесос', categoryName: 'Покупки', amount: 30000, date: '2026-10-25' }];
        const withCredit = [...events, ev({ categoryName: 'Покупки', priority: 'LOW', factAmount: 30000, description: 'Пылесос', onCredit: true })];
        const all = totalsRows({ ...OCT, creditPurchases: onlyCredit }, withCredit, 'EXPENSE', 'past', '2026-11-12', []);
        expect(plain(all.map(r => r.name))).toEqual(['Жильё и быт', 'Прочее', 'Продукты', 'Покупки']);
        expect(plain(all[3])).toEqual({ name: 'Покупки', type: 'EXPENSE', priority: 'LOW', fact: 0, plan: 0, dash: true,
            note: 'без плана · и 30 000 ₽ частями — ниже', forecast: null, credit: 30000 });
        // Доходов это не касается.
        expect(plain(totalsRows({ ...OCT, creditPurchases: onlyCredit }, withCredit, 'INCOME', 'past', '2026-11-12', []).map(r => r.name)))
            .not.toContain('Покупки');
    });

    it('записи без названий — датами', () => {
        const income = totalsRows(OCT, events, 'INCOME', 'past', '2026-11-12', []);
        expect(plain(income.map(r => [r.name, r.note]))).toEqual([
            ['Зарплата', 'план 75 000 · ±0 · 10 и 25 окт.'], ['Подработка', 'без плана'],
        ]);
        // Стенд 30.11: «Продукты» июля без названий — 27 дат строкой. Больше пяти дней — числом записей.
        const daily = Array.from({ length: 7 }, (_, i) => ev({ categoryName: 'Продукты', factAmount: 100, date: `2026-10-0${i + 1}` }));
        const many = totalsRows(OCT, daily, 'EXPENSE', 'past', '2026-11-12', []);
        expect(plain(many.find(r => r.name === 'Продукты')!.note)).toBe('план 15 000 · +2 300 · 7 записей');
        const five = totalsRows(OCT, daily.slice(2), 'EXPENSE', 'past', '2026-11-12', []);
        expect(plain(five.find(r => r.name === 'Продукты')!.note)).toBe('план 15 000 · +2 300 · 3, 4, 5, 6 и 7 окт.');
    });

    it('правило пяти записей — своей функцией', () => {
        expect(plain(recordNames(['А', 'Б', 'А', 'В', 'Г', 'Д', 'Е', 'Ж']))).toBe('А · Б · В · Г · Д · и ещё 2');
        expect(plain(recordNames([]))).toBe('');
    });

    // Ноябрь доски S5-W1: сегодня 12-е.
    const nov = report([
        row({ categoryName: 'Продукты', planned: 15000, fact: 5640, priority: 'MEDIUM' }),
        row({ categoryName: 'Жильё и быт', planned: 25000, fact: 0 }),
        row({ categoryName: 'Связь и подписки', planned: 1600, fact: 0 }),
    ]);
    const novEvents = [
        ev({ categoryName: 'Продукты', priority: 'MEDIUM', factAmount: 5640, description: 'Пятёрочка', date: '2026-11-02' }),
        plan({ categoryName: 'Продукты', priority: 'MEDIUM', plannedAmount: 15000, date: '2026-11-01' }),
        plan({ categoryName: 'Жильё и быт', plannedAmount: 25000, description: 'Аренда', date: '2026-11-12' }),
        plan({ categoryName: 'Связь и подписки', plannedAmount: 800, description: 'Связь', date: '2026-11-15' }),
        plan({ categoryName: 'Связь и подписки', plannedAmount: 800, description: 'Связь', date: '2026-11-25' }),
        plan({ categoryName: 'Связь и подписки', plannedAmount: 800, description: 'Связь', date: '2026-11-03', linkedFactsCount: 1, linkedFactsAmount: 800 }),
    ];
    const bars: CategoryProgressBar[] = [
        { categoryName: 'Продукты', currentFact: 5640, plannedLimit: 15000, percentage: 37, projectionAmount: 16200, forecastEnabled: true, history: [] },
    ];
    const going = totalsRows(nov, novEvents, 'EXPENSE', 'now', '2026-11-12', bars);

    it('месяц идёт: без разницы, «к концу ~» у категорий с прогнозом, прочерк и «впереди» у строки без записей', () => {
        expect(plain(going.map(r => [r.name, r.dash, r.note]))).toEqual([
            ['Продукты', false, 'план 15 000 · к концу ~16 200 · Пятёрочка'],
            ['Жильё и быт', true, 'план 25 000 · впереди: Аренда — сегодня'],
            ['Связь и подписки', true, 'план 1 600 · впереди: Связь — 15 и 25 нояб.'],
        ]);
        // «Впереди: …» — только у строки без записей (п. 7): у «Продуктов» записи есть, план 20-го — не под строкой.
        const later = plan({ categoryName: 'Продукты', priority: 'MEDIUM', plannedAmount: 3000, description: 'Ашан', date: '2026-11-20' });
        expect(plain(totalsRows(nov, [...novEvents, later], 'EXPENSE', 'now', '2026-11-12', bars)[0].note))
            .toBe('план 15 000 · к концу ~16 200 · Пятёрочка');
    });

    it('прогноз — только у идущего месяца', () => {
        expect(plain(totalsRows(nov, novEvents, 'EXPENSE', 'past', '2026-11-12', bars)[0].note)).not.toContain('к концу');
    });

    it('«впереди по плану» — по категориям «план минус записано», где больше нуля', () => {
        const r = report([row({ planned: 15000, fact: 5640 }), row({ planned: 1000, fact: 3000 }), row({ planned: 500, fact: 0 }),
            row({ type: 'INCOME', planned: 75000 }), row({ type: 'FUND_TRANSFER', planned: 8000 })]);
        expect(plain(aheadOfPlan(r))).toBe(9360 + 500);
    });

    it('брони впереди — с датой от сегодня и без записи; ожидания, закрытые и оплаченные частью не в счёт', () => {
        expect(plain(bookingsAhead([
            ...novEvents,
            plan({ plannedAmount: 25000, description: 'Оплачена частью', date: '2026-11-20', linkedFactsCount: 1, linkedFactsAmount: 5000 }),
            plan({ plannedAmount: 300, description: 'Стрижка', priority: 'MEDIUM', date: '2026-11-20' }),
            plan({ plannedAmount: 300, description: 'Вчера', date: '2026-11-11' }),
            plan({ plannedAmount: 300, description: 'Закрыта по-старому', date: '2026-11-20', factAmount: 300 }),
            plan({ type: 'INCOME', plannedAmount: 45000, description: 'Зарплата', date: '2026-11-25' }),
        ], '2026-11-12'))).toBe('Аренда — сегодня, Связь — 15 нояб., Связь — 25 нояб.');
    });

    it('доходы впереди — суммой и датой; частично полученный — остатком', () => {
        expect(plain(incomeAhead([
            plan({ type: 'INCOME', plannedAmount: 45000, date: '2026-11-25' }),
            plan({ type: 'INCOME', plannedAmount: 30000, date: '2026-11-12', linkedFactsCount: 1, linkedFactsAmount: 10000 }),
            plan({ type: 'INCOME', plannedAmount: 30000, date: '2026-11-10' }),
        ], '2026-11-12'))).toBe('20 000 — сегодня, 45 000 — 25 нояб.');
    });
});

describe('«Кроме этого — в «Ушло» не входит» (п. 5)', () => {
    it('отложено — по копилкам из записей месяца; строки нет без отложенного', () => {
        const events = [
            ev({ type: 'FUND_TRANSFER', categoryName: 'Накопление', targetFundName: 'Отпуск', factAmount: 8000 }),
            plan({ type: 'FUND_TRANSFER', categoryName: 'Накопление', targetFundName: 'Отпуск', plannedAmount: 8000, linkedFactsCount: 1, linkedFactsAmount: 8000 }),
            // План копилки — только из строк плана, даже если у записи стоит сумма плана.
            ev({ type: 'FUND_TRANSFER', categoryName: 'Накопление', targetFundName: 'НЗ', factAmount: 2000, plannedAmount: 2000 }),
            plan({ type: 'FUND_TRANSFER', categoryName: 'Накопление', targetFundName: 'Машина', plannedAmount: 5000 }),
        ];
        expect(plain(beyondSaved(events))).toEqual({ total: 10000, note: 'Отпуск 8 000 · план 8 000; НЗ 2 000 · без плана' });
        expect(plain(beyondSaved([events[3]]))).toBeNull();
    });

    it('куплено в кредит — из списка отчёта; строки нет без покупок', () => {
        expect(plain(beyondCredit([{ description: 'Ноутбук', categoryName: 'Покупки', amount: 64000, date: '2026-10-07' },
            { description: null, categoryName: 'Техника', amount: 1000.5, date: '2026-10-09' }]))).toEqual({
            total: 65000.5, note: 'Ноутбук, «Покупки»; «Техника». Возвращаешь платежами — они в «Ушло» своего месяца.',
        });
        expect(plain(beyondCredit([]))).toBeNull();
        const four = ['А', 'Б', 'В', 'Г'].map(d => ({ description: d, categoryName: 'К', amount: 1, date: '2026-10-01' }));
        expect(plain(beyondCredit(four)!.note)).toBe('А, «К»; Б, «К»; В, «К» и ещё 1. Возвращаешь платежами — они в «Ушло» своего месяца.');
    });
});

describe('пусто (п. 8)', () => {
    const base = { today: '2026-11-12', firstRowDate: '2026-10-03', recorded: false };

    it('новый человек: текущий месяц — его первый, записей нет', () => {
        expect(plain(totalsEmpty({ ...base, month: '2026-11', firstRowDate: '2026-11-12' }))).toBe('new');
        expect(plain(totalsEmpty({ ...base, month: '2026-11', firstRowDate: null }))).toBe('new');
        // Ревью #258: первая строка — план следующего месяца (зарплата 5-го у первого входа 30-го) — всё равно первый раз,
        // а не «записей нет, selfin считает с 5 дек.».
        expect(plain(totalsEmpty({ ...base, today: '2026-11-30', month: '2026-11', firstRowDate: '2026-12-05' }))).toBe('new');
    });

    it('месяц раньше первого', () => {
        expect(plain(totalsEmpty({ ...base, month: '2026-09' }))).toBe('before');
    });

    it('прошедший месяц после первого без записей', () => {
        expect(plain(totalsEmpty({ ...base, month: '2026-10' }))).toBe('none');
        expect(plain(totalsEmpty({ ...base, month: '2026-08', firstRowDate: null }))).toBe('none');
    });

    it('с записями, идущий месяц давнего человека и будущий месяц — обычный экран', () => {
        expect(plain(totalsEmpty({ ...base, month: '2026-10', recorded: true }))).toBeNull();
        expect(plain(totalsEmpty({ ...base, month: '2026-11' }))).toBeNull();
        expect(plain(totalsEmpty({ ...base, month: '2026-12' }))).toBeNull();
    });
});

describe('подсказки первого раза (п. 9)', () => {
    const on: HintsSettings = { off: false, closed: [] };

    it('обе — в месяце с записями', () => {
        expect(plain(firstTotals(true, on))).toEqual(['totals', 'totals-row']);
    });

    it('закрытая крестиком больше не показывается', () => {
        expect(plain(firstTotals(true, { off: false, closed: ['totals'] }))).toEqual(['totals-row']);
    });

    it('выключены все — нет; настройки не пришли — нет', () => {
        expect(plain(firstTotals(true, { off: true, closed: [] }))).toEqual([]);
        expect(plain(firstTotals(true, null))).toEqual([]);
    });

    it('месяц без записей — нет', () => {
        expect(plain(firstTotals(false, on))).toEqual([]);
    });
});

describe('по дням (пп. 10, 11)', () => {
    const events = [
        plan({ plannedAmount: 25000, date: '2026-10-12', categoryName: 'Жильё и быт' }),
        ev({ factAmount: 2100, date: '2026-10-04', categoryName: 'Жильё и быт' }),
        ev({ factAmount: 25000, date: '2026-10-12', categoryName: 'Жильё и быт' }),
        ev({ factAmount: 1100, date: '2026-10-19', categoryName: 'Жильё и быт' }),
        ev({ factAmount: 500, date: '2026-10-04', categoryName: 'Продукты' }),
        plan({ plannedAmount: 3000, date: '2026-10-01', categoryName: 'Продукты' }),
        ev({ factAmount: 64000, date: '2026-10-07', categoryName: 'Покупки', onCredit: true }),
        ev({ type: 'FUND_TRANSFER', factAmount: 8000, date: '2026-10-05', categoryName: 'Накопление' }),
        ev({ type: 'INCOME', factAmount: 75000, date: '2026-10-10', categoryName: 'Зарплата' }),
    ];

    it('категория: записанное нарастающим итогом, план ступенями', () => {
        expect(plain(dayPoints(events, '2026-10', 'EXPENSE', 'Жильё и быт'))).toEqual({
            days: 31, fact: [[4, 2100], [12, 27100], [19, 28200]], plan: [[12, 25000]],
        });
    });

    it('весь месяц — все категории расходов, без покупок в кредит и переводов в копилку', () => {
        expect(plain(dayPoints(events, '2026-10', 'EXPENSE'))).toEqual({
            days: 31, fact: [[4, 2600], [12, 27600], [19, 28700]], plan: [[1, 3000], [12, 28000]],
        });
    });
});

describe('лист категории (пп. 11–14)', () => {
    it('вид листа: ожидание со строками — недели; бронь, хотелка и ожидание без строк — по именам', () => {
        expect(plain(sheetKind('MEDIUM', 4))).toBe('weeks');
        expect(plain(sheetKind('MEDIUM', 0))).toBe('pairs');
        expect(plain(sheetKind('HIGH', 4))).toBe('pairs');
        expect(plain(sheetKind('LOW', 4))).toBe('pairs');
    });

    it('бронь: план и записи рядом по имени; запись к брони — к своему плану под любым названием', () => {
        const events = [
            plan({ plannedAmount: 25000, description: 'Аренда', date: '2026-10-12', linkedFactsCount: 1, linkedFactsAmount: 25000 }),
            ev({ factAmount: 25000, description: 'Перевод хозяину', date: '2026-10-12', parentEventId: 'p-arenda' }),
            ev({ factAmount: 2100, description: 'Леруа', date: '2026-10-04' }),
            ev({ factAmount: 1100, description: 'Фикс Прайс', date: '2026-10-19' }),
            plan({ plannedAmount: 1500, description: 'Вода', date: '2026-10-28' }),
            ev({ factAmount: 900, description: 'вода ', date: '2026-10-29' }),
            ev({ factAmount: 9999, description: 'Чужая', categoryName: 'Продукты' }),
        ];
        events[1].parentEventId = events[0].id;
        expect(plain(namePairs(events, 'Жильё и быт', 'EXPENSE', '2026-11-12'))).toEqual([
            { name: 'Аренда', amount: '25 000 ₽', sub: 'по плану 25 000 · записано 12 окт.', ahead: false },
            { name: 'Леруа', amount: '2 100 ₽', sub: 'без плана · 4 окт.', ahead: false },
            { name: 'Фикс Прайс', amount: '1 100 ₽', sub: 'без плана · 19 окт.', ahead: false },
            { name: 'Вода', amount: '900 ₽', sub: 'по плану 1 500 · записано 29 окт.', ahead: false },
        ]);
    });

    it('план без записи: впереди — «впереди», прошедший — прочерк', () => {
        const events = [
            plan({ plannedAmount: 25000, description: 'Аренда', date: '2026-11-12' }),
            plan({ plannedAmount: 800, description: 'Связь', date: '2026-11-03' }),
        ];
        expect(plain(namePairs(events, 'Жильё и быт', 'EXPENSE', '2026-11-12'))).toEqual([
            { name: 'Аренда', amount: 'впереди', sub: 'по плану 25 000 · сегодня', ahead: true },
            { name: 'Связь', amount: '—', sub: 'по плану 800 · 3 нояб.', ahead: false },
        ]);
    });

    it('ожидание — недели правилом журнала; будущие — «впереди», идущая помечена', () => {
        const food = { categoryId: 'c-food', categoryName: 'Продукты', priority: 'MEDIUM' as const };
        const events = [
            plan({ ...food, plannedAmount: 6000, date: '2026-11-02', linkedFactsCount: 2, linkedFactsAmount: 3100 }),
            plan({ ...food, plannedAmount: 3000, date: '2026-11-09', linkedFactsCount: 1, linkedFactsAmount: 2540 }),
            plan({ ...food, plannedAmount: 3000, date: '2026-11-16' }),
        ];
        expect(plain(categoryWeeks(events, 'Продукты', 2026, 10, '2026-11-12'))).toEqual([
            { label: '2–8 нояб.', plan: 'по плану 6 000', amount: '3 100 ₽', ahead: false },
            { label: '9–15 нояб. · идёт', plan: 'по плану 3 000', amount: '2 540 ₽', ahead: false },
            { label: '16–22 нояб.', plan: 'по плану 3 000', amount: 'впереди', ahead: true },
        ]);
    });

    it('шапка листа: прошедший — разница, ожидание — «около»; идущий — «месяц идёт» и прогноз, без разницы', () => {
        expect(plain(sheetHead({ type: 'EXPENSE', priority: 'HIGH', fact: 28200, plan: 25000, forecast: null }, 'past', 'октябрь')))
            .toEqual({ sub: 'октябрь · бронь', plan: 'по плану 25 000 · +3 200' });
        expect(plain(sheetHead({ type: 'EXPENSE', priority: 'MEDIUM', fact: 5640, plan: 15000, forecast: 16200 }, 'now', 'ноябрь')))
            .toEqual({ sub: 'ноябрь · ожидание · месяц идёт, к концу ~16 200', plan: 'по плану около 15 000' });
        expect(plain(sheetHead({ type: 'INCOME', priority: 'HIGH', fact: 6000, plan: 0, forecast: null }, 'past', 'октябрь')))
            .toEqual({ sub: 'октябрь · доход', plan: 'без плана' });
    });
});

// ── П8 спринта 9: «обычно ~», «Крупное — кроме броней», «Остатки — из банка» (спека 2026-12-18, 3.3–3.5) ──────────

describe('«обычно ~» в пояснении строки (П8, 3.3)', () => {
    const r = report([
        row({ categoryName: 'Продукты', planned: 14000, fact: 17300, priority: 'MEDIUM' }),
        row({ categoryName: 'Аренда', planned: 25000, fact: 25000 }),
        row({ categoryName: 'Зарплата', type: 'INCOME', planned: 75000, fact: 75000, priority: 'MEDIUM' }),
    ]);
    const usual = (name: string) => ({ Продукты: 17000, Аренда: 25000, Зарплата: 75000 } as Record<string, number>)[name] ?? null;
    const notes = (state: 'past' | 'now') => plain(totalsRows(r, [], 'EXPENSE', state, '2026-11-12', [], usual).map(x => x.note));

    it('после разницы, перед записями — только у ожидания прошедшего месяца', () => {
        expect(notes('past')).toEqual(['план 25 000 · ±0', 'план 14 000 · +3 300 · обычно ~17 000']);
        expect(notes('now')).toEqual(['план 25 000', 'план 14 000']);
        expect(plain(totalsRows(r, [], 'INCOME', 'past', '2026-11-12', [], usual).map(x => x.note))).toEqual(['план 75 000 · ±0']);
    });

    it('нет числа — нет и слова', () => {
        expect(plain(totalsRows(r, [], 'EXPENSE', 'past', '2026-11-12', [], () => null).map(x => x.note))).toEqual(['план 25 000 · ±0', 'план 14 000 · +3 300']);
    });
});

describe('«Крупное — кроме броней» (П8, 3.4)', () => {
    const fact = (over: Partial<FinancialEvent>) => ev({ priority: 'MEDIUM', categoryName: 'Продукты', ...over });

    it('вид — у самой записи: ожидание в категории брони входит, бронь — нет; хотелка входит', () => {
        const list = largest([
            ev({ factAmount: 25000, description: 'Аренда' }),
            ev({ factAmount: 2400, description: 'Леруа', priority: 'MEDIUM', date: '2026-10-09' }),
            fact({ factAmount: 3500, description: 'Концерт', categoryName: 'Досуг и поездки', priority: 'LOW', date: '2026-10-18' }),
        ]);
        expect(list.map(b => [b.name, b.category, b.amount, b.date])).toEqual([
            ['Концерт', 'Досуг и поездки', 3500, '2026-10-18'], ['Леруа', 'Жильё и быт', 2400, '2026-10-09'],
        ]);
    });

    it('без покупок частями, переводов в копилки, доходов и планов без записи; пять; равные — раньше по дате', () => {
        const list = largest([
            fact({ factAmount: 64000, description: 'Ноутбук', onCredit: true }),
            ev({ type: 'FUND_TRANSFER', factAmount: 8000, priority: 'MEDIUM' }),
            fact({ type: 'INCOME', factAmount: 6000 }),
            fact({ eventKind: 'PLAN', plannedAmount: 9000 }),
            fact({ factAmount: 1900, description: 'Ozon', date: '2026-10-27' }),
            fact({ factAmount: 1900, description: 'Анализы', date: '2026-10-21' }),
            fact({ factAmount: 2300, date: '2026-10-05' }),
            fact({ factAmount: 2000, description: 'Перекрёсток' }),
            fact({ factAmount: 2100, description: 'Магнит' }),
            fact({ factAmount: 500, description: 'Кофе' }),
        ]);
        expect(list.map(b => b.name)).toEqual(['Продукты', 'Магнит', 'Перекрёсток', 'Анализы', 'Ozon']);
    });
});

describe('«Остатки — из банка» (П8, 3.5)', () => {
    const acc = (over: Partial<Account>): Account => ({
        id: 'a-main', name: 'Основная', kind: 'DEBIT', trackBalance: true, purposeCategoryId: null, purposeCategoryName: null,
        creditLimit: null, availableFloor: null, isDefault: true, sortOrder: 0, balance: null, balanceDate: null, debt: null,
        allocatedThisMonth: null, floorSuggestion: null, ...over,
    });
    const cp = (accountId: string, date: string, amount: number): BalanceCheckpoint => ({
        id: `${accountId}-${date}`, date, amount, accountId, accountName: '', createdAt: `${date}T10:00:00`, computedBalance: null, drift: null,
    });
    const ACCOUNTS = [
        acc({ id: 'a-save', name: 'Накопительная', kind: 'DEPOSIT', isDefault: false }),
        acc({ id: 'a-credit', name: 'Кредитка', kind: 'CREDIT', isDefault: false, creditLimit: 150000 }),
        acc({}),
        acc({ id: 'a-quiet', name: 'Вторая', isDefault: false }),
    ];
    const fund = (name: string, accountId: string | null) => ({ name, accountId }) as TargetFund;

    it('в порядке «Денег»; «было» — до 1-го числа, без него — первое в месяце; одно обновление — одно число; долг — от лимита', () => {
        const lines = plain(monthBalances(ACCOUNTS, [
            cp('a-main', '2026-09-28', 38400), cp('a-main', '2026-10-12', 40000), cp('a-main', '2026-10-28', 46200),
            cp('a-credit', '2026-10-28', 96000),
            cp('a-save', '2026-10-01', 150000), cp('a-save', '2026-10-28', 160000),
            cp('a-quiet', '2026-09-10', 5000),
        ], [fund('Отпуск', 'a-save'), fund('НЗ', 'a-save'), fund('Ремонт', null)], '2026-10'));
        expect(lines).toEqual([
            { name: 'Основная', value: '38 400 → 46 200', note: 'обновлено 28 сент. и 28 окт.' },
            { name: 'Кредитка', value: 'долг 54 000', note: 'обновлено 28 окт.' },
            { name: 'Накопительная', value: '150 000 → 160 000', note: 'обновлено 1 и 28 окт. · копилки «Отпуск», «НЗ»' },
        ]);
    });

    it('долг кредитки «было → стало», не ниже нуля; без обновлений в месяце — строки нет', () => {
        expect(plain(monthBalances(ACCOUNTS, [cp('a-credit', '2026-10-01', 160000), cp('a-credit', '2026-10-28', 96000)], [], '2026-10')))
            .toEqual([{ name: 'Кредитка', value: 'долг 0 → долг 54 000', note: 'обновлено 1 и 28 окт.' }]);
        expect(monthBalances(ACCOUNTS, [cp('a-main', '2026-09-28', 38400)], [], '2026-10')).toEqual([]);
    });

    it('до месяца обновлений нет — «было» первое в месяце; обновление 1-го числа — «было» оно, а не прежнее', () => {
        expect(plain(monthBalances([acc({})], [cp('a-main', '2026-10-05', 30000), cp('a-main', '2026-10-12', 31000), cp('a-main', '2026-10-28', 46200)], [], '2026-10')))
            .toEqual([{ name: 'Основная', value: '30 000 → 46 200', note: 'обновлено 5 и 28 окт.' }]);
        expect(plain(monthBalances([acc({})], [cp('a-main', '2026-09-28', 38400), cp('a-main', '2026-10-01', 39000), cp('a-main', '2026-10-28', 46200)], [], '2026-10')))
            .toEqual([{ name: 'Основная', value: '39 000 → 46 200', note: 'обновлено 1 и 28 окт.' }]);
    });

    it('карта, которой нет среди живых, — не в списке', () => {
        expect(monthBalances([acc({})], [cp('a-gone', '2026-10-05', 1000), cp('a-main', '2026-10-05', 500)], [], '2026-10').map(l => l.name)).toEqual(['Основная']);
    });
});
