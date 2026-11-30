import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import {
    firstMonthInside, monthLabel, monthLink, monthParam, monthsView, monthsWindow, monthState, rowLevels, windowTitle,
} from './months';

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
