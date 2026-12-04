import { describe, expect, it } from 'vitest';
import { buildLongChart, buildLongMonths, buildRubleTicks, fmtAxisRub } from './longHorizon';
import { fmtRub } from './format';
import type { PocketResponse, UpcomingItem } from '../types/api';

type Point = PocketResponse['trajectory'][number];

const item = (
    date: string,
    amount: number,
    type: UpcomingItem['type'],
    description: string,
    categoryName = 'Прочее',
): UpcomingItem => ({
    id: `${type}-${date}-${description}`,
    date,
    categoryName,
    amount,
    description,
    overdue: false,
    wishlist: false,
    priority: type === 'INCOME' ? 'HIGH' : 'MEDIUM',
    type,
});

function buildDays(
    startIso: string,
    count: number,
    make: (iso: string, i: number) => Partial<Point>,
): Point[] {
    const [y, m, d] = startIso.split('-').map(Number);
    const out: Point[] = [];
    for (let i = 0; i < count; i++) {
        const dt = new Date(y, m - 1, d + i);
        const iso = `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`;
        out.push({
            date: iso,
            balance: 50_000,
            income: 0,
            expense: 0,
            balanceWithForecast: null,
            items: [],
            ...make(iso, i),
        });
    }
    return out;
}

function makePocket(
    trajectory: Point[],
    opts: {
        endDate?: string;
        buffer?: number;
        minDate?: string;
        minBalance?: number;
    } = {},
): PocketResponse {
    const endDate = opts.endDate ?? trajectory[trajectory.length - 1].date;
    const term = trajectory.filter(t => t.date <= endDate);
    let minPt = term[0];
    for (const pt of term) if (pt.balance < minPt.balance) minPt = pt;
    const minDate = opts.minDate ?? minPt.date;
    const minBalance = opts.minBalance ?? minPt.balance;
    const buffer = opts.buffer ?? 0;
    return {
        pocket: minBalance - buffer,
        currentBalance: trajectory[0]?.balance ?? 0,
        buffer,
        checkpointDate: trajectory[0]?.date ?? null,
        horizon: { type: 'MONTHS', endDate, label: `3 мес (до ${endDate.slice(8, 10)}.${endDate.slice(5, 7)})`, fallback: false },
        minPoint: { date: minDate, balance: minBalance, drivenBy: null },
        minPointWithForecast: null,
        breakdown: [],
        trajectory,
        wishlistCandidates: [],
        upcoming: [],
        pocketAfterCreditRestore: null,
        pocketWithDeposits: null,
        pocketWithForecast: null,
        planHasExpectations: true,
    };
}

describe('fmtAxisRub и buildRubleTicks', () => {
    it('форматирует ноль, тысячи, миллионы и знак минуса компактно', () => {
        expect(fmtAxisRub(0)).toBe('0');
        expect(fmtAxisRub(750)).toBe('750');
        expect(fmtAxisRub(50_000)).toBe('50 тыс');
        expect(fmtAxisRub(-12_400)).toBe('−12 тыс');
        expect(fmtAxisRub(1_500_000)).toBe('1,5 млн');
        expect(fmtAxisRub(12_000_000)).toBe('12 млн');
    });

    it('безопасно строит сетку на нулях, одинаковых, отрицательных и миллионных значениях', () => {
        expect(buildRubleTicks(0, 0).values).toContain(0);
        expect(buildRubleTicks(50_000, 50_000).values).toContain(0);
        const neg = buildRubleTicks(-40_000, -10_000);
        expect(neg.values[0]).toBeLessThanOrEqual(-40_000);
        expect(neg.values).toContain(0);
        const huge = buildRubleTicks(0, 3_400_000);
        expect(huge.values).toContain(0);
        expect(huge.max).toBeGreaterThanOrEqual(3_400_000);
        expect(huge.values.length).toBeLessThanOrEqual(6);
    });
});

describe('buildLongChart — рублёвая шкала, НЗ, вода и строгий срез horizon.endDate', () => {
    it('отрезает информационный хвост за horizon.endDate и отмечает минимум и конец срока', () => {
        const traj = buildDays('2026-12-02', 10, (iso, i) => ({
            balance: iso === '2026-12-04' ? 17_000 : iso === '2026-12-06' ? 92_000 : iso === '2026-12-10' ? -50_000 : 50_000 + i * 1_000,
        }));
        // horizon.endDate = 2026-12-06; точки 07..11 дек. (с −50 000) — хвост и не должны попадать
        const m = buildLongChart(makePocket(traj, { endDate: '2026-12-06' }), 'narrow');
        expect(m.points.map(p => p.date)).toEqual(['2026-12-02', '2026-12-03', '2026-12-04', '2026-12-05', '2026-12-06']);
        expect(m.water).toBe(false);
        expect(m.low).toMatchObject({ date: '2026-12-04', balance: 17_000 });
        expect(m.end).toMatchObject({ date: '2026-12-06', balance: 92_000 });
        expect(m.linePath).not.toContain('NaN');
    });

    it('строит воду при минусе, туман при НЗ и пунктир прогноза при balanceWithForecast', () => {
        const traj = buildDays('2026-12-02', 90, iso => ({
            balance: iso === '2027-01-24' ? -12_400 : iso === '2027-02-28' ? 148_600 : 60_000,
            balanceWithForecast: iso === '2027-01-24' ? -24_000 : 52_000,
        }));
        const wide = buildLongChart(makePocket(traj, { buffer: 15_000 }), 'wide');
        expect(wide.water).toBe(true);
        expect(wide.mistY).not.toBeNull();
        expect(wide.mistY!).toBeLessThan(wide.zeroY);
        expect(wide.usualLinePath).not.toBeNull();
        expect(wide.ticks.some(t => t.value === 0)).toBe(true);
        expect(wide.ticks.some(t => t.value < 0)).toBe(true);
    });

    it('одинаковые/нулевые остатки и один день не дают NaN', () => {
        const flat = buildLongChart(makePocket(buildDays('2026-12-02', 30, () => ({ balance: 0 }))), 'narrow');
        expect(flat.linePath).not.toContain('NaN');
        expect(flat.areaPath).not.toContain('NaN');
        const single = buildLongChart(makePocket(buildDays('2026-12-02', 1, () => ({ balance: 50_000 }))), 'narrow');
        expect(single.points).toHaveLength(1);
        expect(single.linePath).not.toContain('NaN');
    });
});

describe('buildLongMonths — неполные месяцы, минусы, пустые дни, знаки и строгий горизонт', () => {
    it('честно отмечает неполный первый и последний месяц, полные месяцы без диапазона, хвост отброшен', () => {
        // 2 дек. 2026 .. 5 мар. 2027, но horizon.endDate = 2 мар. 2027
        const traj = buildDays('2026-12-02', 94, iso => {
            if (iso === '2026-12-24') return { balance: 21_600, expense: 42_000, items: [item(iso, 42_000, 'EXPENSE', 'Аренда')] };
            if (iso === '2026-12-25') return { balance: 116_600, income: 95_000, items: [item(iso, 95_000, 'INCOME', 'Зарплата')] };
            if (iso === '2027-01-15') {
                return {
                    balance: 85_000,
                    income: 45_000,
                    expense: 12_000,
                    items: [item(iso, 45_000, 'INCOME', 'Аванс'), item(iso, 12_000, 'EXPENSE', 'Связь')],
                };
            }
            if (iso === '2027-03-02') return { balance: 154_200, expense: 5_000, items: [item(iso, 5_000, 'EXPENSE', 'Продукты')] };
            if (iso === '2027-03-04') return { balance: -99_000, expense: 250_000, items: [item(iso, 250_000, 'EXPENSE', 'Хвост')] };
            return { balance: 90_000 };
        });

        const months = buildLongMonths(makePocket(traj, { endDate: '2027-03-02' }));
        expect(months.map(m => [m.key, m.partial, m.rangeLabel])).toEqual([
            ['2026-12', true, '2–31 дек.'],
            ['2027-01', false, null],
            ['2027-02', false, null],
            ['2027-03', true, '1–2 мар.'],
        ]);

        // Декабрь: мин 21 600 (24 дек.), приход +95 000, расход 42 000
        expect(months[0]).toMatchObject({
            minBalance: 21_600,
            minDate: '2026-12-24',
            totalIncome: 95_000,
            totalExpense: 42_000,
            hasGlobalMin: true,
            hasWater: false,
        });

        // Январь: день с доходом и расходом одновременно показывает оба знака
        const mixed = months[1].keyDays.find(d => d.date === '2027-01-15')!;
        expect(mixed.flow).toBe(`+${fmtRub(45_000)} · ${fmtRub(-12_000)}`);
        expect(mixed.summary).toBe('Аванс и ещё 1');

        // Февраль: пустой месяц без событий всё равно имеет опорный день и все 28 дней в allDays
        expect(months[2].totalIncome).toBe(0);
        expect(months[2].totalExpense).toBe(0);
        expect(months[2].keyDays).toHaveLength(1);
        expect(months[2].keyDays[0].summary).toBe('Плановых строк нет');
        expect(months[2].allDays).toHaveLength(28);

        // Март: хвост 3–5 мар. не вошёл, конец строго 2 мар. (154 200)
        expect(months[3]).toMatchObject({
            endDate: '2027-03-02',
            endBalance: 154_200,
            hasHorizonEnd: true,
            hasWater: false,
        });
        expect(months[3].allDays.map(d => d.date)).toEqual(['2027-03-01', '2027-03-02']);
    });

    it('6 мес с минусом в апреле и задетым НЗ в январе: флаги hasWater и belowBuffer честные', () => {
        const traj = buildDays('2026-12-02', 183, iso => {
            if (iso === '2027-01-24') return { balance: 10_000, expense: 40_000, items: [item(iso, 40_000, 'EXPENSE', 'Аренда')] };
            if (iso === '2027-04-24') return { balance: -12_400, expense: 145_000, items: [item(iso, 145_000, 'EXPENSE', 'ТО авто')] };
            return { balance: 80_000 };
        });
        const months = buildLongMonths(makePocket(traj, { buffer: 15_000 }));
        const jan = months.find(m => m.key === '2027-01')!;
        const apr = months.find(m => m.key === '2027-04')!;
        expect(jan.hasWater).toBe(false);
        expect(jan.belowBuffer).toBe(true);
        expect(apr.hasWater).toBe(true);
        expect(apr.belowBuffer).toBe(false);
        expect(apr.sparkZeroY).not.toBeNull();
    });
});
