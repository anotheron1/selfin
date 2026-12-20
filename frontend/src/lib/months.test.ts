import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import {
    average, cardsByMonth, cardsLine, cardsPhrase, categoryMonths, categoryPhrase, extremesPhrase, firstMonthInside, monthLabel,
    monthLink, monthParam, monthsView, monthsWindow, monthState, pastMonths, rowLevels, sheetHint, usualLabel, windowAverages, windowPlateTitle,
    windowTitle,
} from './months';
import type { PlanHint } from './planHints';
import type { FinancialEvent, MultiMonthReport, MultiMonthRow } from '../types/api';

/** «По месяцам» (срез 5, пп. 15–17; решения 68, 69). Окно — местными датами, как periodRange (ANO-220). */
describe('окно', () => {
    const tz = process.env.TZ;
    beforeAll(() => { process.env.TZ = 'Europe/Moscow'; });
    afterAll(() => { process.env.TZ = tz; });

    it('«3 мес» и «6 мес» кончаются выбранным месяцем, а не сегодняшним', () => {
        expect(monthsWindow('3m', 2026, 9)).toEqual({ startDate: '2026-08-01', endDate: '2026-10-31' });
        expect(monthsWindow('6m', 2026, 9)).toEqual({ startDate: '2026-05-01', endDate: '2026-10-31' });
        expect(monthsWindow('6m', 2026, 1)).toEqual({ startDate: '2025-09-01', endDate: '2026-02-28' });
    });

    it('«Год» — январь — декабрь выбранного года, какой бы месяц ни был выбран', () => {
        expect(monthsWindow('year', 2026, 9)).toEqual({ startDate: '2026-01-01', endDate: '2026-12-31' });
        expect(monthsWindow('year', 2025, 0)).toEqual({ startDate: '2025-01-01', endDate: '2025-12-31' });
    });

    it('надпись окна', () => {
        expect(windowTitle('6m', 2026, 9)).toBe('май – октябрь 2026');
        // Через год — короткими: «сентябрь 2026 – февраль 2027» на 390 не помещалась.
        expect(windowTitle('3m', 2026, 0)).toBe('нояб. 2025 – янв. 2026');
        expect(windowTitle('6m', 2027, 1)).toBe('сент. 2026 – февр. 2027');
        expect(windowTitle('6m', 2026, 11)).toBe('июль – декабрь 2026');
        expect(windowTitle('year', 2026, 9)).toBe('2026');
    });
});

describe('вид', () => {
    it('следует за периодом: «3 мес», «6 мес» — столбцы, «Год» — клетки', () => {
        expect(monthsView('3m', null)).toBe('bars');
        expect(monthsView('6m', null)).toBe('bars');
        expect(monthsView('year', null)).toBe('cells');
    });

    it('значок подменяет вид периода', () => {
        expect(monthsView('year', 'bars')).toBe('bars');
        expect(monthsView('6m', 'cells')).toBe('cells');
    });
});

describe('нажатие', () => {
    it('«Итоги месяца» берут месяц из адреса; чужое — текущий месяц', () => {
        expect(monthParam('2026-10')).toBe('2026-10');
        expect(['2026-13', '2026-1', 'октябрь', '', null].map(monthParam)).toEqual([null, null, null, null, null]);
        expect(monthLabel('2026-10')).toBe('октябрь 2026');
    });

    it('месяц — его итоги; клетка — ещё и категория', () => {
        expect(monthLink('2026-10')).toBe('/analytics?month=2026-10');
        expect(monthLink('2026-10', 'Кафе и доставка')).toBe('/analytics?month=2026-10&category=%D0%9A%D0%B0%D1%84%D0%B5+%D0%B8+%D0%B4%D0%BE%D1%81%D1%82%D0%B0%D0%B2%D0%BA%D0%B0');
        expect(new URLSearchParams(monthLink('2026-10', 'Кафе и доставка').split('?')[1]).get('category')).toBe('Кафе и доставка');
    });
});

describe('клетки «Года»', () => {
    it('месяц прошёл, идёт или впереди — от сегодня', () => {
        expect(['2026-10', '2026-11', '2026-12'].map(m => monthState(m, '2026-11-30'))).toEqual(['past', 'now', 'ahead']);
    });

    it('ступень — по самой строке: меньшее — 1, большее — 5, между — по доле', () => {
        const past = (n: number) => Array<'past'>(n).fill('past');
        expect(rowLevels([100, 200, 300, 400, 500], past(5))).toEqual([1, 2, 3, 4, 5]);
        // Другая строка с суммами в десять раз больше — те же ступени: строки между собой не сравниваются.
        expect(rowLevels([1000, 5000, 3000], past(3))).toEqual([1, 5, 3]);
    });

    it('строка из одного месяца и из одинаковых сумм — средняя ступень', () => {
        expect(rowLevels([7000], ['past'])).toEqual([3]);
        expect(rowLevels([2000, 2000, 2000], ['past', 'past', 'past'])).toEqual([3, 3, 3]);
    });

    it('месяц без записей — пустая клетка, впереди — без ступени', () => {
        expect(rowLevels([null, 0, 400, 800, 600, 300], ['past', 'past', 'past', 'past', 'now', 'ahead']))
            .toEqual([null, null, 1, 5, 3, null]);
    });

    it('идущий месяц шкалу не сжимает: его малая сумма — нижняя ступень, а не сдвиг всей строки', () => {
        expect(rowLevels([1000, 3000, 100], ['past', 'past', 'now'])).toEqual([1, 5, 1]);
        expect(rowLevels([1000, 3000, 2000], ['past', 'past', 'now'])).toEqual([1, 5, 3]);
        // Больше всех прошедших — верхняя ступень, шестой нет.
        expect(rowLevels([1000, 3000, 9000], ['past', 'past', 'now'])).toEqual([1, 5, 5]);
        // Без прошедших месяцев — средняя ступень и у идущего.
        expect(rowLevels([500, null], ['now', 'ahead'])).toEqual([3, null]);
    });
});

describe('месяцы до первой записи', () => {
    it('отчёт начался внутри окна — с какого месяца; с начала окна — ничего', () => {
        expect(firstMonthInside(['2026-03', '2026-04'], '2026-01-01')).toBe('марта');
        expect(firstMonthInside(['2026-05', '2026-06'], '2026-05-01')).toBeNull();
        expect(firstMonthInside([], '2026-01-01')).toBeNull();
    });
});

/** П8.2 «По месяцам» (спека 2026-12-18-p8-totals-design.md, раздел 4; доски P8-P1, P8-P2, P8-X2). */
describe('П8.2: фразы окна, «на картах», «в среднем», лист категории', () => {
    const MONTHS = ['2026-05', '2026-06', '2026-07', '2026-08', '2026-09', '2026-10', '2026-11', '2026-12'];
    const row = (type: MultiMonthRow['type'], label: string, actual: (number | null)[], planned: number[] = []): MultiMonthRow =>
        ({ type, label, categoryType: type === 'CATEGORY' ? 'EXPENSE' : null,
            values: MONTHS.map((month, i) => ({ month, actual: actual[i] ?? null, planned: planned[i] ?? 0 })) });
    // Ноябрь идёт, декабрь впереди — их числа в средних быть не должны.
    const REPORT: MultiMonthReport = {
        months: MONTHS,
        rows: [
            row('TOTAL_INCOME', 'Доходы', [75000, 75000, 80000, 75000, 75000, 81000, 99999, null]),
            row('TOTAL_EXPENSE', 'Расходы', [58200, 61400, 66000, 61600, 64200, 72850, 99999, null]),
            row('CATEGORY', 'Продукты', [16000, 16100, 17000, 16900, 17200, 17300, 99999, null],
                [15000, 15000, 16000, 15000, 15000, 15200, 15000, 15000]),
            row('TOTAL_FUND_TRANSFER', 'Накопление', [8000, 8000, 8000, 8000, 8000, 8000, 99999, null]),
        ],
    };
    const TODAY = '2026-11-19';
    /** Суммы — с неразрывным пробелом (fmtNum); в проверках — обычный. */
    const plain = <T,>(x: T): T => JSON.parse(JSON.stringify(x).replace(/\u00a0/g, ' '));
    const past = pastMonths(REPORT.months, TODAY);

    it('прошедшие — до идущего месяца', () => {
        expect(past).toEqual(MONTHS.slice(0, 6));
    });

    it('«в среднем» — за прошедшие, до сотен; без записей — ноль; прошедших нет — null', () => {
        // (16000 + 16100 + 17000 + 16900 + 17200 + 17300) / 6 = 16 750 → 16 800.
        expect(average(REPORT.rows[2], past)).toBe(16800);
        // План: (15000×4 + 16000 + 15200) / 6 = 15 200.
        expect(average(REPORT.rows[2], past, 'planned')).toBe(15200);
        expect(average(row('CATEGORY', 'Пусто', [null, null, null, null, null, 600]), past)).toBe(100);
        expect(average(REPORT.rows[2], [])).toBeNull();
    });

    it('первая фраза: пришло, ушло, отложено — за прошедшие месяцы', () => {
        // Пришло (75000×4 + 80000 + 81000) / 6 = 76 833 → 76 800; ушло 384 250 / 6 = 64 042 → 64 000.
        expect(windowAverages(REPORT, past)).toEqual({ income: 76800, out: 64000, saved: 8000 });
    });

    it('переводов в копилки не было — без «отложено»', () => {
        const none = { ...REPORT, rows: REPORT.rows.map(r => r.type === 'TOTAL_FUND_TRANSFER'
            ? row('TOTAL_FUND_TRANSFER', 'Накопление', [null, null, null, null, null, null, 5000, null]) : r) };
        expect(windowAverages(none, past)?.saved).toBeNull();
        // 100 ₽ за шесть месяцев — в среднем 17 ₽, до сотен — ноль: «отложено 0 ₽» не пишется.
        const tiny = { ...REPORT, rows: REPORT.rows.map(r => r.type === 'TOTAL_FUND_TRANSFER'
            ? row('TOTAL_FUND_TRANSFER', 'Накопление', [null, null, 100, null, null, null]) : r) };
        expect(windowAverages(tiny, past)?.saved).toBeNull();
        // Сняли больше, чем положили: снятие — перевод с минусом, «отложено» с минусом не пишется.
        const out = { ...REPORT, rows: REPORT.rows.map(r => r.type === 'TOTAL_FUND_TRANSFER'
            ? row('TOTAL_FUND_TRANSFER', 'Накопление', [10000, -16000, null, null, null, null]) : r) };
        expect(windowAverages(out, past)?.saved).toBeNull();
        expect(windowAverages(REPORT, [])).toBeNull();
    });

    it('больше и меньше всего — из прошедших; месяц один или суммы равны — фразы нет', () => {
        expect(plain(extremesPhrase(REPORT, past, TODAY))).toEqual({
            lead: 'Больше всего ушло в октябре — 72 850', rest: ', меньше всего в мае — 58 200.' });
        expect(extremesPhrase(REPORT, ['2026-10'], TODAY)).toBeNull();
        expect(extremesPhrase(REPORT, [], TODAY)).toBeNull();
        const flat = { ...REPORT, rows: [row('TOTAL_EXPENSE', 'Расходы', [500, 500])] };
        expect(extremesPhrase(flat, ['2026-05', '2026-06'], TODAY)).toBeNull();
    });

    const cards = cardsByMonth([
        { date: '2026-05-31', cards: 32400 }, { date: '2026-06-30', cards: 35000 }, { date: '2026-07-31', cards: 37000 },
        { date: '2026-08-31', cards: 36000 }, { date: '2026-09-30', cards: 38400 }, { date: '2026-10-31', cards: 46200 },
        { date: '2026-11-19', cards: 48800 },
    ], TODAY);

    it('линия: у прошедших — конец месяца, у идущего — сегодня, впереди — нет', () => {
        expect(cardsLine(REPORT.months, cards)).toEqual([32400, 35000, 37000, 36000, 38400, 46200, 48800, null]);
        // Сервер уже в декабре, телефон ещё 30 ноября: декабрьской точки нет, ноябрь — по концу месяца.
        expect(cardsLine(MONTHS.slice(5), cardsByMonth([{ date: '2026-11-30', cards: 7 }, { date: '2026-12-01', cards: 9 }], '2026-11-30')))
            .toEqual([null, 7, null]);
    });

    it('третья фраза: идущий месяц в окне — «сейчас»; окно в прошлом — «к концу»; точка одна — без второй половины', () => {
        expect(plain(cardsPhrase(REPORT.months, cards, TODAY))).toEqual({ lead: 'На картах сейчас — 48 800', rest: ', в конце мая было 32 400.' });
        expect(plain(cardsPhrase(MONTHS.slice(0, 6), cards, TODAY)))
            .toEqual({ lead: 'На картах к концу октября — 46 200', rest: ', в конце мая было 32 400.' });
        expect(plain(cardsPhrase(['2026-10'], cards, TODAY))).toEqual({ lead: 'На картах к концу октября — 46 200.', rest: null });
        expect(cardsPhrase(MONTHS, new Map(), TODAY)).toBeNull();
    });

    it('заголовок плашки — первый и последний месяц окна', () => {
        expect(windowPlateTitle(MONTHS.slice(0, 6), TODAY)).toBe('Май — октябрь');
        expect(windowPlateTitle(['2026-10'], TODAY)).toBe('Октябрь');
    });

    it('лист категории: фраза и месяцы свежими сверху', () => {
        expect(plain(categoryPhrase(REPORT.rows[2], past, TODAY))).toEqual({ avg: 16800, rest: ' — по плану 15 200. В октябре — 17 300.' });
        expect(plain(categoryPhrase(row('CATEGORY', 'Покупки', [2000, 2200]), ['2026-05', '2026-06'], TODAY)))
            .toEqual({ avg: 2100, rest: '. В июне — 2 200.' });
        expect(categoryPhrase(REPORT.rows[2], [], TODAY)).toBeNull();
        expect(categoryMonths(REPORT.rows[2], past).slice(0, 2)).toEqual([
            { month: '2026-10', actual: 17300, planned: 15200 }, { month: '2026-09', actual: 17200, planned: 15000 }]);
    });
});

/** Подсказка к плану в листе категории (П8.2, 4.4) — из П8.1, не своя. Ноябрь идёт, подсказки — у октября. */
describe('подсказка в листе категории', () => {
    const usual = { avg: 16900, months: [{ month: '2026-07', amount: 16400 }, { month: '2026-08', amount: 16900 }, { month: '2026-09', amount: 17400 }] };
    const hint: PlanHint = { category: 'Продукты', categoryId: 'cat-1', row: { recurringFrequency: 'MONTHLY' } as FinancialEvent,
        current: 15000, usual, amount: 17000, gap: 1900 };
    const plan = (closed: string[] | null) => ({ month: '2026-10', hints: [hint], settings: closed && { off: false, closed } });
    const food: MultiMonthRow = { type: 'CATEGORY', label: 'Продукты', categoryType: null, values: [] };

    it('та же, что в «Плане на ноябрь», — у категории расходов с тем же именем', () => {
        expect(sheetHint(plan([]), { ...food, categoryType: 'EXPENSE' })).toBe(hint);
        expect(sheetHint(plan([]), { ...food, label: 'Кафе', categoryType: 'EXPENSE' })).toBeNull();
        expect(sheetHint(plan([]), { ...food, categoryType: 'INCOME' })).toBeNull();
        expect(sheetHint(null, { ...food, categoryType: 'EXPENSE' })).toBeNull();
    });

    it('«Не сейчас» у плашки «Итогов» скрывает и здесь; прошлый месяц — нет; настроек нет — подсказки нет', () => {
        expect(sheetHint(plan(['plan-2026-10']), { ...food, categoryType: 'EXPENSE' })).toBeNull();
        expect(sheetHint(plan(['plan-2026-09', 'today-1']), { ...food, categoryType: 'EXPENSE' })).toBe(hint);
        expect(sheetHint(plan(null), { ...food, categoryType: 'EXPENSE' })).toBeNull();
    });

    it('линия «обычно ~17 000 — июль — сентябрь»: до 500 выше 10 000, месяцы окна «обычно»', () => {
        const months = ['2026-06', '2026-07', '2026-08', '2026-09', '2026-10', '2026-11'];
        expect(usualLabel(usual, '2026-11-19', months).replace(/\u00a0/g, ' ')).toBe('обычно ~17 000 — июль — сентябрь');
    });

    it('окно без месяцев «обычно» — с годом: «июль» не прочтётся как июль на графике', () => {
        const y2025 = Array.from({ length: 12 }, (_, i) => `2025-${String(i + 1).padStart(2, '0')}`);
        expect(usualLabel(usual, '2026-11-19', y2025).replace(/\u00a0/g, ' ')).toBe('обычно ~17 000 — июль — сентябрь 2026');
        expect(usualLabel(usual, '2026-11-19', ['2026-08', '2026-09', '2026-10']).replace(/\u00a0/g, ' ')).toBe('обычно ~17 000 — июль — сентябрь 2026');
    });
});
