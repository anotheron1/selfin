import { describe, expect, it, vi } from 'vitest';

/** Что читает подсказка к плану (П8, спека 3.2–3.3; ревью #310): окна отчётов и строк впереди. */
vi.mock('../../api', () => ({
    fetchAnalyticsReport: vi.fn(async () => ({
        planFact: { categories: [], totalPlannedIncome: 0, totalFactIncome: 0, totalPlannedExpense: 0, totalFactExpense: 0 },
        priorityBreakdown: {}, creditPurchases: [], firstRowDate: null,
    })),
    fetchEvents: vi.fn(async () => []),
    fetchMultiMonthReport: vi.fn(async () => ({ months: [], rows: [] })),
    fetchPocket: vi.fn(), createPlanWithFact: vi.fn(), updateEvent: vi.fn(),
}));

import { fetchAnalyticsReport, fetchEvents, fetchMultiMonthReport } from '../../api';
import { loadPlanHints } from './PlanHints';

describe('loadPlanHints', () => {
    it('месяц — последний прошедший; «обычно» — три полных месяца до него; строки — с 1-го идущего на год вперёд', async () => {
        const d = await loadPlanHints('2026-12-20');
        expect(d.month).toBe('2026-11');
        expect(fetchAnalyticsReport).toHaveBeenCalledWith('2026-11-01');
        expect(fetchEvents).toHaveBeenCalledWith('2026-11-01', '2026-11-30');
        expect(fetchMultiMonthReport).toHaveBeenCalledWith('2026-08-01', '2026-10-31');
        expect(fetchEvents).toHaveBeenCalledWith('2026-12-01', '2027-12-20');
    });

    it('в январе — декабрь прошлого года, окно через год назад', async () => {
        vi.mocked(fetchMultiMonthReport).mockClear();
        const d = await loadPlanHints('2027-01-09');
        expect(d.month).toBe('2026-12');
        expect(fetchMultiMonthReport).toHaveBeenCalledWith('2026-09-01', '2026-11-30');
    });
});
