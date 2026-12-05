import { describe, expect, it } from 'vitest';
import { buildBreakdownDates, buildHorizonSummary, horizonEndBalance } from './todayForecast';
import { fmtRub } from './format';
import type { PocketResponse } from '../types/api';

type Line = PocketResponse['breakdown'][number];
const line = (type: string, amount: number, details: string[] = []): Line =>
    ({ type: type as Line['type'], label: 'подпись бэка', amount, details });

function pocket(over: Partial<PocketResponse> = {}): PocketResponse {
    return {
        pocket: 17_000,
        currentBalance: 48_800,
        buffer: 0,
        checkpointDate: '2026-11-12',
        horizon: { type: 'NEXT_INCOME', endDate: '2026-11-25', label: 'до дохода 25.11', fallback: false },
        minPoint: { date: '2026-11-24', balance: 17_000, drivenBy: null },
        minPointWithForecast: null,
        breakdown: [
            line('STARTING_BALANCE', 48_800),
            line('PLANNED_EXPENSES', -31_800),
            line('TRAJECTORY_MIN', 17_000),
            line('POCKET', 17_000),
        ],
        trajectory: [
            { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-11-24', balance: 17_000, income: 0, expense: 31_800, balanceWithForecast: null, items: [] },
            { date: '2026-11-25', balance: 107_000, income: 90_000, expense: 0, balanceWithForecast: null, items: [] },
        ],
        wishlistCandidates: [],
        upcoming: [],
        pocketAfterCreditRestore: null,
        pocketWithDeposits: null,
        pocketWithForecast: null,
        planHasExpectations: true,
        ...over,
    };
}

describe('horizonEndBalance — строго точка horizon.endDate, без информационного хвоста', () => {
    it('берёт баланс точки horizon.endDate, а не последнюю точку траектории с хвостом §3.9', () => {
        const p = pocket({
            horizon: { type: 'NEXT_INCOME', endDate: '2026-11-20', label: 'до дохода 20.11', fallback: false },
            minPoint: { date: '2026-11-19', balance: 17_000, drivenBy: null },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-11-19', balance: 17_000, income: 0, expense: 31_800, balanceWithForecast: null, items: [] },
                { date: '2026-11-20', balance: 107_000, income: 90_000, expense: 0, balanceWithForecast: null, items: [] },
                // Информационный хвост (до today + 7 дней): не должен попадать в «По плану на 20 нояб.»
                { date: '2026-11-22', balance: 62_000, income: 0, expense: 45_000, balanceWithForecast: null, items: [] },
                { date: '2026-11-24', balance: 12_000, income: 0, expense: 50_000, balanceWithForecast: null, items: [] },
            ],
        });
        expect(horizonEndBalance(p)).toBe(107_000);
    });

    it('не подставляет последнюю точку, если horizon.endDate отсутствует в траектории', () => {
        const p = pocket({
            horizon: { type: 'NEXT_INCOME', endDate: '2026-11-25', label: 'до дохода 25.11', fallback: false },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-11-26', balance: 99_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            ],
        });
        expect(horizonEndBalance(p)).toBeNull();
    });

    it('возвращает ноль и отрицательный остаток на конец срока без вычета НЗ', () => {
        const zero = pocket({
            buffer: 10_000,
            trajectory: [
                { date: '2026-11-17', balance: 10_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-11-25', balance: 0, income: 0, expense: 10_000, balanceWithForecast: null, items: [] },
            ],
        });
        expect(horizonEndBalance(zero)).toBe(0);

        const minus = pocket({
            buffer: 10_000,
            trajectory: [
                { date: '2026-11-17', balance: 10_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-11-25', balance: -12_500, income: 0, expense: 22_500, balanceWithForecast: null, items: [] },
            ],
        });
        expect(horizonEndBalance(minus)).toBe(-12_500);
    });
});

describe('buildHorizonSummary — без повтора срока в шапке и с «По плану на …»', () => {
    it('в обычном режиме без fallback не повторяет дату срока из «Свободно до …», но показывает «По плану на …»', () => {
        const next = buildHorizonSummary(pocket());
        expect(next.horizonNote).toBeNull();
        expect(next.endBalance).toEqual({ label: 'По плану на 25 нояб.', amount: fmtRub(107_000) });

        const m3 = buildHorizonSummary(pocket({
            horizon: { type: 'MONTHS', endDate: '2027-02-17', label: '3 мес (до 17.02)', fallback: false },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2027-02-17', balance: 184_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            ],
        }));
        expect(m3.horizonNote).toBeNull();
        expect(m3.endBalance).toEqual({ label: 'По плану на 17 февр.', amount: fmtRub(184_000) });
    });

    it('в режиме нехватки или задетого НЗ показывает срок из horizon.label', () => {
        const gap = buildHorizonSummary(pocket({
            pocket: -5_000,
            minPoint: { date: '2026-11-24', balance: -5_000, drivenBy: 'Аренда' },
            horizon: { type: 'SECOND_INCOME', endDate: '2026-12-25', label: 'до 2-го дохода 25.12', fallback: false },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-12-25', balance: 145_000, income: 90_000, expense: 0, balanceWithForecast: null, items: [] },
            ],
        }));
        expect(gap.horizonNote).toBe('Срок — до 2-го дохода 25.12');
        expect(gap.endBalance).toEqual({ label: 'По плану на 25 дек.', amount: fmtRub(145_000) });

        const nz = buildHorizonSummary(pocket({
            pocket: -3_000,
            buffer: 20_000,
            minPoint: { date: '2026-11-24', balance: 17_000, drivenBy: null },
        }));
        expect(nz.horizonNote).toBe('Срок — до дохода 25.11');
        expect(nz.endBalance).toEqual({ label: 'По плану на 25 нояб.', amount: fmtRub(107_000) });
    });

    it('при fallback берёт готовый horizon.label движка без разбора слов и хардкода 30 дней', () => {
        const noSecond = buildHorizonSummary(pocket({
            horizon: { type: 'SECOND_INCOME', endDate: '2026-12-17', label: 'до 17.12 (второй доход не найден)', fallback: true },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-12-17', balance: 82_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            ],
        }));
        expect(noSecond.horizonNote).toBe('Срок — до 17.12 (второй доход не найден)');
        expect(noSecond.endBalance).toEqual({ label: 'По плану на 17 дек.', amount: fmtRub(82_000) });

        const noIncomes = buildHorizonSummary(pocket({
            horizon: { type: 'NEXT_INCOME', endDate: '2026-12-17', label: '30 дней вперёд (нет плановых доходов)', fallback: true },
            trajectory: [
                { date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-12-17', balance: 17_000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            ],
        }));
        expect(noIncomes.horizonNote).toBe('Срок — 30 дней вперёд (нет плановых доходов)');
        expect(noIncomes.endBalance).toEqual({ label: 'По плану на 17 дек.', amount: fmtRub(17_000) });

        const blankLabel = buildHorizonSummary(pocket({
            horizon: { type: 'NEXT_INCOME', endDate: '2026-12-17', label: '', fallback: true },
            trajectory: [{ date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] }],
        }));
        expect(blankLabel.horizonNote).toBe('Срок — до 17 дек.');
        expect(blankLabel.endBalance).toBeNull();
    });
});

describe('buildBreakdownDates — дата самого низкого остатка и короткая фраза', () => {
    it('в обычном состоянии срок уже назван в шапке: показывает дату минимума и короткое пояснение', () => {
        const dNext = buildBreakdownDates(pocket());
        const d3m = buildBreakdownDates(pocket({
            horizon: { type: 'MONTHS', endDate: '2027-02-17', label: '3 мес (до 17.02)', fallback: false },
        }));

        expect(dNext.horizonLine).toBeNull();
        expect(d3m.horizonLine).toBeNull();
        expect(dNext.minLine).toBe('Самый низкий остаток — 24 нояб.');
        expect(d3m.minLine).toBe('Самый низкий остаток — 24 нояб.');
        expect(d3m.note).toBe('Расходы и доходы ниже — до этого дня; дальше по плану не ниже.');
    });

    it('минимум сегодня: называет «сегодня» и короткую фразу', () => {
        const d = buildBreakdownDates(pocket({
            minPoint: { date: '2026-11-17', balance: 48_800, drivenBy: null },
        }));
        expect(d.horizonLine).toBeNull();
        expect(d.minLine).toBe('Самый низкий остаток — сегодня, 17 нояб.');
        expect(d.note).toBe('Расходы и доходы ниже — на сегодня; дальше по плану не ниже.');
    });

    it('минимум совпадает с концом срока: без лишнего «дальше не ниже»', () => {
        const d = buildBreakdownDates(pocket({
            horizon: { type: 'MONTHS', endDate: '2027-02-17', label: '3 мес (до 17.02)', fallback: false },
            minPoint: { date: '2027-02-17', balance: 1_000, drivenBy: 'Коммуналка' },
        }));
        expect(d.horizonLine).toBeNull();
        expect(d.minLine).toBe('Самый низкий остаток — 17 февр.');
        expect(d.note).toBe('Расходы и доходы ниже — до этого дня.');
    });

    it('при нехватке, НЗ или fallback показывает и срок из horizon.label, и дату минимума', () => {
        const d = buildBreakdownDates(pocket({
            pocket: -8_000,
            buffer: 5_000,
            horizon: { type: 'SECOND_INCOME', endDate: '2026-12-17', label: 'до 17.12 (второй доход не найден)', fallback: true },
            minPoint: { date: '2026-11-24', balance: -3_000, drivenBy: 'Аренда' },
        }));
        expect(d.horizonLine).toBe('Срок — до 17.12 (второй доход не найден)');
        expect(d.minLine).toBe('Самый низкий остаток — 24 нояб.');
        expect(d.note).toBe('Расходы и доходы ниже — до этого дня; дальше по плану не ниже.');
    });
});

