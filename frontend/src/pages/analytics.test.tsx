/**
 * «Итоги месяца» (срез 5, пп. 5–14; решения 66, 67, 70, 71; доски S5-B1, S5-W1, S5-W3, S5-W4, S5-E2, S5-X1). Разметка —
 * на сервере, как months.test.tsx; нажатия и листы проверяет стенд. Счёт — lib/monthTotals.test.ts.
 */
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import { TotalsBody } from './Analytics';
import { DayChart } from '../components/analytics/CategorySheet';
import type { AnalyticsReport, CategoryPlanFact, FinancialEvent, HintsSettings } from '../types/api';

const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&nbsp;|\s+/g, ' ').trim();
const render = (node: React.ReactNode) =>
    renderToStaticMarkup(<StaticRouter location="/analytics">{node}</StaticRouter>).replace(/ /g, ' ');

let n = 0;
const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: `e${++n}`, date: '2026-10-10', categoryId: 'c-home', categoryName: 'Жильё и быт', type: 'EXPENSE',
    plannedAmount: null, factAmount: null, status: 'EXECUTED', priority: 'HIGH', description: null, rawInput: null,
    createdAt: '2026-10-01T10:00:00', eventKind: 'FACT', parentEventId: null, linkedFactsCount: 0, linkedFactsAmount: null,
    parentPlanDescription: null, ...over,
});
const row = (over: Partial<CategoryPlanFact>): CategoryPlanFact => ({
    categoryName: 'Жильё и быт', type: 'EXPENSE', planned: 0, fact: 0, delta: 0, priority: 'HIGH', ...over,
});
const report = (categories: CategoryPlanFact[], over: Partial<AnalyticsReport> = {}): AnalyticsReport => {
    const sum = (t: string, k: 'planned' | 'fact') => categories.filter(c => c.type === t).reduce((s, c) => s + c[k], 0);
    return {
        planFact: {
            categories, totalPlannedIncome: sum('INCOME', 'planned'), totalFactIncome: sum('INCOME', 'fact'),
            totalPlannedExpense: sum('EXPENSE', 'planned'), totalFactExpense: sum('EXPENSE', 'fact'),
        },
        priorityBreakdown: { highPlanned: 25000, highFact: 28200, mediumPlanned: 15000, mediumFact: 17300, lowPlanned: 0, lowFact: 0, totalIncomeFact: 0 },
        creditPurchases: [], firstRowDate: '2026-10-03', ...over,
    };
};

const OCT = report([
    row({ categoryName: 'Зарплата', type: 'INCOME', planned: 40000, fact: 40000 }),
    row({ categoryName: 'Жильё и быт', planned: 25000, fact: 28200 }),
    row({ categoryName: 'Продукты', planned: 15000, fact: 17300, priority: 'MEDIUM' }),
]);
const OCT_EVENTS = [
    ev({ factAmount: 28200, description: 'Аренда' }),
    ev({ categoryName: 'Продукты', priority: 'MEDIUM', factAmount: 17300, description: 'Пятёрочка' }),
    ev({ categoryName: 'Зарплата', type: 'INCOME', factAmount: 40000 }),
];
const ON: HintsSettings = { off: false, closed: [] };
const body = (month: string, rep: AnalyticsReport, events: FinancialEvent[], hints: HintsSettings | null = null) => render(
    <TotalsBody month={month} today="2026-11-12" data={{ report: rep, events, bars: [] }} hints={hints} onHints={() => {}}
        onGo={() => {}} category={null} onCategoryClosed={() => {}} />);

describe('прошедший месяц (S5-B1, S5-X1)', () => {
    const html = body('2026-10', OCT, OCT_EVENTS);

    it('открыт сразу, без «посмотреть»: «Чем кончился октябрь», три фразы и четвёртая', () => {
        expect(text(html)).not.toMatch(/посмотреть|свернуть/);
        expect(text(html)).toContain('Чем кончился октябрь');
        expect(text(html)).toContain('Пришло 40 000 ₽ — по плану 40 000');
        expect(text(html)).toContain('Ушло 45 500 ₽ — по плану 40 000');
        expect(text(html)).toContain('Ушло и отложено на 5 500 ₽ больше, чем пришло.');
    });

    it('разница у фраз — только на 1440; итоги плашек — только на 390 (решение 71)', () => {
        expect(html).toMatch(/<span class="hidden lg:inline"> · (<!-- -->)?\+5 500<\/span>/);
        expect(html).toMatch(/<div class="lg:hidden">[\s\S]*?Ушло[\s\S]*?по плану 40 000 · \+5 500/);
        expect(text(html)).toContain('за чертой — 5 500');
    });

    it('строки от большего к меньшему, разница со знаком; справа — «Октябрь по дням»', () => {
        expect(text(html)).toMatch(/Жильё и быт 28 200 ₽ план 25 000 · \+3 200 · Аренда .*Продукты 17 300 ₽ план 15 000 · \+2 300 · Пятёрочка/);
        expect(html).toContain('lg:grid-cols-[minmax(0,1fr)_440px]');
        expect(text(html)).toContain('Октябрь по дням');
    });

    it('«Кроме этого» — только с данными', () => {
        expect(text(html)).not.toContain('Кроме этого');
        const credit = body('2026-10', { ...OCT, creditPurchases: [{ description: 'Ноутбук', categoryName: 'Продукты', amount: 64000, date: '2026-10-07' }] }, OCT_EVENTS);
        expect(text(credit)).toContain('Кроме этого — в «Ушло» не входит Куплено в кредит 64 000 ₽ Ноутбук, «Продукты».');
        expect(text(credit)).toContain('и 64 000 ₽ в кредит — ниже');
    });
});

describe('месяц идёт (S5-W1, решение 70)', () => {
    const nov = report([row({ planned: 25000, fact: 0 }), row({ categoryName: 'Продукты', planned: 15000, fact: 5640, priority: 'MEDIUM' })]);
    const html = body('2026-11', nov, [
        ev({ categoryName: 'Продукты', priority: 'MEDIUM', factAmount: 5640, date: '2026-11-02', description: 'Пятёрочка' }),
        ev({ eventKind: 'PLAN', status: 'PLANNED', plannedAmount: 25000, description: 'Аренда', date: '2026-11-12' }),
    ]);

    it('«месяц идёт», «по плану на месяц», «впереди по плану» с бронями; четвёртой фразы и разницы нет', () => {
        expect(text(html)).toContain('Ноябрь — месяц идёт');
        expect(text(html)).toContain('Ушло 5 640 ₽ — по плану на месяц 40 000.');
        expect(text(html)).toContain('Впереди по плану ещё 34 360 ₽ — Аренда — сегодня.');
        expect(text(html)).not.toMatch(/больше, чем|ровно столько|за чертой/);
        expect(text(html)).toContain('Жильё и быт — план 25 000 · впереди: Аренда — сегодня');
        expect(text(html)).not.toMatch(/[+−]\d/);
    });
});

describe('пусто (п. 8)', () => {
    it('новый человек — что здесь будет, пример, «Записать трату» и план месяца (S5-W4)', () => {
        const html = body('2026-11', report([row({ planned: 25000 })], { firstRowDate: '2026-11-10' }),
            [ev({ eventKind: 'PLAN', status: 'PLANNED', plannedAmount: 25000, description: 'Аренда', date: '2026-11-15' })]);
        expect(text(html)).toContain('Здесь — итоги месяца');
        expect(text(html)).toContain('«Продукты — 17 300 ₽, по плану 15 000»');
        expect(text(html)).toContain('Записать трату');
        expect(text(html)).toContain('В плане на ноябрь Ушло 0 ₽ — по плану на месяц 25 000.');
        expect(text(html)).toContain('Жильё и быт — план 25 000 · впереди: Аренда — 15 нояб.');
    });

    it('месяц раньше первой записи — сказано прямо и «К октябрю» (S5-E2)', () => {
        const html = body('2026-09', report([]), []);
        expect(text(html)).toBe('В сентябре записей нет selfin считает с 3 окт. — с первой записи. К октябрю');
    });

    it('прошедший месяц без записей — «записей нет», план — если был', () => {
        expect(text(body('2026-10', report([]), []))).toBe('В октябре записей нет');
        expect(text(body('2026-10', report([row({ planned: 800 })]), [ev({ eventKind: 'PLAN', plannedAmount: 800 })])))
            .toContain('В плане на октябрь');
    });
});

describe('подсказки первого раза (п. 9, S5-W3)', () => {
    it('две — у итога и у первой строки, «Скрыть все» — у первой', () => {
        const html = body('2026-10', OCT, OCT_EVENTS, ON);
        expect(text(html)).toMatch(/Числа — как было на самом деле\. Рядом — сколько стояло в плане\. Скрыть все подсказки/);
        expect(text(html)).toContain('Нажми на категорию — что в ней и по дням.');
        expect(html.match(/Скрыть все подсказки/g)).toHaveLength(1);
    });

    it('выключены — нет', () => {
        expect(text(body('2026-10', OCT, OCT_EVENTS, { off: true, closed: [] }))).not.toContain('Числа — как было');
    });
});

describe('по дням (пп. 10, 11)', () => {
    const series = { days: 30, fact: [[2, 1300], [12, 5640]] as [number, number][], plan: [[1, 6000]] as [number, number][] };

    it('идущий месяц: черта «сегодня», пунктир к концу месяца — только с прогнозом', () => {
        const going = render(<DayChart series={series} mon="нояб." today={12} forecast={16200} />);
        expect(text(going)).toContain('к концу месяца');
        expect(text(going)).toContain('черта — сегодня');
        expect(text(render(<DayChart series={series} mon="нояб." today={12} />))).not.toContain('к концу месяца');
    });

    it('прошедший месяц: ни черты, ни пунктира', () => {
        const past = text(render(<DayChart series={series} mon="окт." today={null} forecast={16200} />));
        expect(past).not.toMatch(/сегодня|к концу месяца/);
        expect(past).toContain('30 окт.');
    });
});

describe('сторожа по исходнику', () => {
    const src = readFileSync(new URL('./Analytics.tsx', import.meta.url), 'utf8');

    it('«Аналитика» не зовёт старую выборку хотелок (ANO-161)', () => {
        expect(src).not.toMatch(/fetchWishlist/);
    });

    it('форма «Записать трату» живёт над экраном: первая запись не снимает её вместе со строкой «Отменить» (ревью #258)', () => {
        const wrapper = src.slice(src.indexOf('export function TotalsBody'), src.indexOf('function TotalsView'));
        expect(wrapper).toMatch(/\{adding && <QuickAddModal preset=\{\{ type: 'EXPENSE' \}\} onClose=\{\(\) => setAdding\(false\)\}/);
        expect(src.match(/<QuickAddModal/g)).toHaveLength(1);
        expect(src).toContain('onClick={onAdd}>Записать трату</Button>');
    });

    it('старое ушло: раскрытие, таблица план-факт, полосы и «Структура месяца» (задача 3.9)', () => {
        expect(src).not.toMatch(/showPlanFact|PlanFactSection|PlanFactGroup|CategoryProgressSection|BudgetStructureSection|ОТЧЁТ ПЛАН-ФАКТ/);
    });
});
