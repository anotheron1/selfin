import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { LongHorizonChart, LongHorizonMonths } from './LongHorizon';
import type { PocketResponse, UpcomingItem } from '../../types/api';

const ev = (date: string, amount: number, type: UpcomingItem['type'], description: string): UpcomingItem => ({
    id: `e-${date}-${description}`, date, categoryName: 'Обязательные платежи', amount, description,
    overdue: false, wishlist: false, priority: 'HIGH', type,
});

function sample(opts: { endDate?: string; buffer?: number; dipInApril?: boolean } = {}): PocketResponse {
    const start = new Date(2026, 11, 2); // 2026-12-02
    const days = opts.dipInApril ? 183 : 91;
    const trajectory = Array.from({ length: days }, (_, i) => {
        const dt = new Date(start.getFullYear(), start.getMonth(), start.getDate() + i);
        const date = `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`;
        if (date === '2026-12-24') return { date, balance: 21_600, income: 0, expense: 42_000, balanceWithForecast: null, items: [ev(date, 42_000, 'EXPENSE', 'Аренда')] };
        if (date === '2026-12-25') return { date, balance: 116_600, income: 95_000, expense: 0, balanceWithForecast: null, items: [ev(date, 95_000, 'INCOME', 'Зарплата')] };
        if (opts.dipInApril && date === '2027-04-24') return { date, balance: -12_400, income: 0, expense: 145_000, balanceWithForecast: null, items: [ev(date, 145_000, 'EXPENSE', 'ТО авто')] };
        return { date, balance: 90_000, income: 0, expense: 0, balanceWithForecast: null, items: [] };
    });
    const endDate = opts.endDate ?? trajectory[trajectory.length - 1].date;
    const min = trajectory.reduce((best, pt) => (pt.balance < best.balance ? pt : best), trajectory[0]);
    const buffer = opts.buffer ?? 15_000;
    return {
        pocket: min.balance - buffer,
        currentBalance: 90_000,
        buffer,
        checkpointDate: '2026-12-01',
        horizon: { type: 'MONTHS', endDate, label: opts.dipInApril ? '6 мес (до 02.06)' : '3 мес (до 02.03)', fallback: false },
        minPoint: { date: min.date, balance: min.balance, drivenBy: null },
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

const clean = (html: string) => html.replace(/\s+/g, ' ');

describe('LongHorizonChart — рублёвая шкала на 390 и 1440', () => {
    it('на 3 мес рисует рублёвые тики, туман НЗ, минимум, конец срока и кликабельные дни', () => {
        const p = sample();
        const html = clean(renderToStaticMarkup(<LongHorizonChart data={p} size="narrow" onDay={() => {}} />));
        expect(html).toContain('data-view="long-chart"');
        expect(html).toContain('data-rub-tick="0"');
        expect(html).toContain('data-layer="mist"');
        expect(html).not.toContain('data-layer="water"');
        expect(html).toContain('data-layer="low"');
        expect(html).toContain('data-layer="horizon-end"');
        // Каждый из 91 дня срока кликабелен (включая пустые дни)
        expect(html.match(/role="button"/g)).toHaveLength(91);
    });

    it('на 6 мес с минусом в апреле на 1440 рисует воду и маркер выбранного дня', () => {
        const p = sample({ dipInApril: true });
        const html = clean(renderToStaticMarkup(<LongHorizonChart data={p} size="wide" selectedDate="2027-04-24" onDay={() => {}} />));
        expect(html).toContain('data-layer="water"');
        expect(html).toContain('data-layer="selected"');
        expect(html).toContain('viewBox="0 0 1140 204"');
    });
});

describe('LongHorizonMonths — свёрнутая иерархия, раскрытие и сетка 1440', () => {
    it('в свёрнутом виде показывает месяц, неполный диапазон, минимум и остаток к концу; приход/расход убраны в раскрытие', () => {
        const p = sample();
        const html = clean(renderToStaticMarkup(<LongHorizonMonths data={p} onDay={() => {}} />));
        expect(html).toContain('lg:grid-cols-2');
        expect(html).toContain('data-month-card="2026-12"');
        expect(html).toContain('Декабрь');
        expect(html).toContain('2–31 дек.');
        expect(html).toContain('мин 21 600 ₽');
        expect(html).toContain('к 31 дек.');
        // Приход/расход не давят свёрнутую строку 390
        expect(html).not.toContain('data-month-flows');
        expect(html).not.toContain('data-month-body');
    });

    it('в раскрытом месяце показывает потоки, строки дней и кнопку «Все дни месяца» для пустых дней', () => {
        const p = sample();
        const html = clean(renderToStaticMarkup(<LongHorizonMonths data={p} initialOpenMonth="2026-12" onDay={() => {}} />));
        expect(html).toContain('data-month-body="2026-12"');
        expect(html).toContain('За 2–31 дек. по плану: +95 000 ₽ · -42 000 ₽');
        expect(html).toContain('data-month-day="2026-12-24"');
        expect(html).toContain('Аренда');
        expect(html).toContain('самый низкий');
        expect(html).toContain('data-month-day="2026-12-25"');
        expect(html).toContain('Зарплата');
        expect(html).toContain('Все дни месяца (30)');
    });
});
