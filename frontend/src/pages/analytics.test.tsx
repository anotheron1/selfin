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
import type { PlanHint } from '../lib/planHints';
import type {
    Account, AnalyticsReport, BalanceCheckpoint, CategoryPlanFact, FinancialEvent, HintsSettings, MultiMonthReport,
} from '../types/api';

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
        expect(text(credit)).toContain('Кроме этого — в «Ушло» не входит Куплено частями 64 000 ₽ Ноутбук, «Продукты».');
        expect(text(credit)).toContain('и 64 000 ₽ частями — ниже');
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

// ── П8 спринта 9 (спека 2026-12-18-p8-totals-design.md, 3.1–3.6; доски P8-A1, P8-X1, P8-S2, P8-S3) ────────────────

describe('П8: «План на ноябрь», «обычно ~», «Крупное», «Остатки»', () => {
    const hint = (category: string, gap: number, over: Partial<PlanHint> = {}): PlanHint => ({
        category, categoryId: `c-${category}`, row: null, current: null, usual: { avg: 2000, months: [] }, amount: 2000, gap, ...over,
    });
    const HINTS = [
        hint('Покупки', 2000),
        hint('Продукты', 1866, { row: ev({ eventKind: 'PLAN', recurringFrequency: 'WEEKLY', plannedAmount: 3500 }), current: 3500, amount: 3900 }),
        hint('Транспорт', 500, { row: ev({ eventKind: 'PLAN', recurringFrequency: 'MONTHLY', plannedAmount: 3000 }), current: 3000, amount: 2500 }),
        hint('Кафе и доставка', 400),
    ];
    const MULTI: MultiMonthReport = { months: ['2026-07', '2026-08', '2026-09'], rows: [{
        type: 'CATEGORY', label: 'Продукты', categoryType: 'EXPENSE',
        values: [['2026-07', 17000], ['2026-08', 16900], ['2026-09', 17200]].map(([month, actual]) => ({ month: month as string, planned: 0, actual: actual as number })),
    }] };
    const CARDS = {
        accounts: [{ id: 'a-main', name: 'Основная', kind: 'DEBIT', trackBalance: true, isDefault: true } as Account],
        checkpoints: [
            { id: 'k1', date: '2026-10-01', amount: 38400, accountId: 'a-main', createdAt: '2026-10-01T09:00:00' },
            { id: 'k2', date: '2026-10-28', amount: 46200, accountId: 'a-main', createdAt: '2026-10-28T09:00:00' },
            { id: 'k3', date: '2026-11-10', amount: 48800, accountId: 'a-main', createdAt: '2026-11-10T09:00:00' },
        ] as BalanceCheckpoint[],
        funds: [],
    };
    const p8 = (month: string, hints: HintsSettings | null, rep: AnalyticsReport = { ...OCT, firstRowDate: '2026-06-02' }, events = OCT_EVENTS) => render(
        <TotalsBody month={month} today="2026-11-12" hints={hints} onHints={() => {}} onGo={() => {}} category={null} onCategoryClosed={() => {}}
            data={{ report: rep, events, bars: [], multi: MULTI, cards: CARDS, plan: { month: '2026-10', hints: HINTS, ahead: [] } }} />);

    it('у последнего прошедшего месяца — после итога, три строки и «и ещё одна»; «Не сейчас»', () => {
        const t = text(p8('2026-10', ON));
        expect(t).toMatch(/Чем кончился октябрь .* План на ноябрь Не сейчас сколько обычно уходит — и сколько стоит в плане\. Решаешь ты /);
        expect(t).toContain('Покупки без плана, обычно ~2 000 Поставить в план');
        expect(t).toContain('Продукты обычно ~3 900 в неделю, по плану 3 500 Поставить 3 900');
        expect(t).toContain('Транспорт обычно ~2 500, по плану 3 000 Поставить 2 500');
        expect(t).toContain('и ещё одна — Кафе и доставка ›');
        expect(t).not.toContain('Кафе и доставка без плана');
        expect(t.indexOf('План на ноябрь')).toBeLessThan(t.indexOf('Куда ушло'));
    });

    it('«Не сейчас» нажато — плашки нет; «Скрыть все» на неё не действует; настройки не пришли — нет', () => {
        expect(text(p8('2026-10', { off: false, closed: ['plan-2026-10'] }))).not.toContain('План на ноябрь');
        expect(text(p8('2026-10', { off: true, closed: ['plan-2026-09'] }))).toContain('План на ноябрь');
        expect(text(p8('2026-10', null))).not.toContain('План на ноябрь');
    });

    it('«обычно ~» — в пояснении ожидания прошедшего месяца, после разницы', () => {
        expect(text(p8('2026-10', ON))).toContain('Продукты 17 300 ₽ план 15 000 · +2 300 · обычно ~17 000 · Пятёрочка');
    });

    it('«Крупное в октябре — кроме броней» и «Остатки за октябрь — из банка» — справа, после «Откуда пришло»', () => {
        const t = text(p8('2026-10', ON));
        expect(t).toContain('Крупное в октябре — кроме броней Пятёрочка 17 300 ₽ Продукты · 10 окт. Брони — в «Куда ушло».');
        expect(t).not.toMatch(/Крупное[^Б]*Аренда/);
        expect(t).not.toContain('пока —');
        expect(t).toContain('Остатки за октябрь — из банка как менялись остатки карт по обновлениям; траты по картам selfin не разносит Основная 38 400 → 46 200 обновлено 1 и 28 окт.');
        expect(t.indexOf('Откуда пришло')).toBeLessThan(t.indexOf('Крупное в октябре'));
        expect(t.indexOf('Крупное в октябре')).toBeLessThan(t.indexOf('Остатки за октябрь'));
    });

    it('месяц идёт (P8-S2): подсказки и «обычно» нет; крупное — «пока — с 1 нояб. по сегодня», «Остатки с 1 нояб.»', () => {
        const nov = report([row({ categoryName: 'Продукты', planned: 15000, fact: 2600, priority: 'MEDIUM' })]);
        const t = text(p8('2026-11', ON, nov, [ev({ categoryName: 'Продукты', priority: 'MEDIUM', factAmount: 2600, date: '2026-11-09', description: 'Перекрёсток' })]));
        expect(t).not.toMatch(/План на|обычно/);
        expect(t).toContain('Крупное в ноябре — кроме броней Перекрёсток 2 600 ₽ Продукты · 9 нояб. Брони — в «Куда ушло». пока — с 1 нояб. по сегодня');
        expect(t).toContain('Остатки с 1 нояб. — из банка');
        expect(t).toContain('Основная 46 200 → 48 800 обновлено 28 окт. и 10 нояб.');
    });

    it('месяц без записей и раньше первой — «Остатки» всё равно есть: обновления остатков — не записи (ревью Codex #310)', () => {
        const none = text(p8('2026-10', ON, report([]), []));
        expect(none).toMatch(/^В октябре записей нет Остатки за октябрь — из банка .* Основная 38 400 → 46 200 обновлено 1 и 28 окт\.$/);
        const before = text(p8('2026-10', ON, report([], { firstRowDate: '2026-11-03' }), []));
        expect(before).toMatch(/^В октябре записей нет selfin считает с 3 нояб\. — с первой записи\. К ноябрю Остатки за октябрь — из банка /);
        const fresh = text(p8('2026-11', ON, report([], { firstRowDate: null }), []));
        expect(fresh).toContain('Записать трату Остатки с 1 нояб. — из банка');
    });

    it('у сентября — ни подсказок, ни своих данных П8 без них; покупки частями — строкой под крупным', () => {
        const sep = text(p8('2026-09', ON, { ...OCT, creditPurchases: [{ description: 'Ноутбук', categoryName: 'Продукты', amount: 64000, date: '2026-09-07' }] }));
        expect(sep).not.toContain('План на');
        expect(sep).toContain('Брони — в «Куда ушло». Покупки частями — в «Кроме этого».');
        expect(sep).not.toContain('Остатки за сентябрь');
    });
});
