/**
 * Опись пейзажа «Сегодня», мини-пейзажа шапки и неба первого входа (П5 спринта 9, решение 81): что пейзаж делал до языка Ж,
 * он делает и после. Проверки — по смыслу, а не по рисунку: склон, слои, солнце, точки ищутся по модели `buildLandscape`.
 * Монотонный склон — landscape.test.ts, «впритык» — gapPlate.test.tsx, шаги и вопросы первого входа — start.test.tsx.
 */
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import { Landscape, PayFlags } from './Landscape';
import AppFrame from '../frame/AppFrame';
import { StartSky } from '../../pages/Start';
import { buildLandscape, type LandSize } from '../../lib/landscape';
import type { PocketResponse, UpcomingItem } from '../../types/api';

const inc = (date: string, amount: number, description: string): UpcomingItem => ({
    id: 'i' + date, date, categoryName: 'Доходы', amount, description, overdue: false, wishlist: false, priority: 'HIGH', type: 'INCOME',
});

/**
 * 12–18 нояб.: аванс 14-го, ниже нуля 15-го, срок кончается зарплатой 17-го, 18-е — хвост под дымкой; НЗ 10 000; обычные траты.
 * `shift` двигает остатки — другие данные при тех же днях.
 */
function pocket(shift = 0): PocketResponse {
    const balances = [48_800, 30_000, 35_000, -6_000, 12_000, 102_000, 98_000].map(b => b + shift);
    const incomes: Record<string, UpcomingItem> = { '2026-11-14': inc('2026-11-14', 5_000, 'Аванс'), '2026-11-17': inc('2026-11-17', 90_000, 'Зарплата') };
    const trajectory = balances.map((balance, i) => {
        const date = `2026-11-${12 + i}`;
        const income = incomes[date];
        return {
            date, balance, income: income?.amount ?? 0, expense: i === 1 ? 18_800 : 0,
            balanceWithForecast: balance - 1_100 * i, items: income ? [income] : [],
        };
    });
    return {
        pocket: 0, currentBalance: balances[0], buffer: 10_000, checkpointDate: '2026-11-12',
        horizon: { type: 'NEXT_INCOME', endDate: '2026-11-17', label: '', fallback: false },
        minPoint: { date: '2026-11-15', balance: balances[3], drivenBy: null },
        trajectory, upcoming: [], breakdown: [],
    } as unknown as PocketResponse;
}

const land = (p: PocketResponse, size: LandSize, extra: Partial<Parameters<typeof Landscape>[0]> = {}) =>
    renderToStaticMarkup(<Landscape data={p} size={size} {...extra} />).replace(/[\u00a0\u202f]/g, ' ');

/** Рисунок гор — всё до склона, без описания для чтения с экрана. */
const art = (html: string) => {
    const slope = html.indexOf('fill="var(--sf-slope)"');
    return html.slice(0, html.lastIndexOf('<path', slope)).replace(/aria-label="[^"]*"/, '');
};

describe.each(['narrow', 'wide'] as const)('опись пейзажа «Сегодня», %s', size => {
    const p = pocket();
    const m = buildLandscape(p, size);
    const html = land(p, size, { selectedDate: '2026-11-13', onDay: () => {}, overlay: () => <g data-overlay="" /> });

    it('1. размер доски: 390 × 270 и 1440 × 300', () => {
        expect(html).toContain(size === 'narrow' ? 'viewBox="0 0 390 270"' : 'viewBox="0 0 1440 300"');
    });
    it('2. склон — остаток по дням', () => {
        expect(html).toContain(`<path d="${m.slopePath}" fill="var(--sf-slope)"`);
    });
    it('3. тёмный слой — с обычными тратами; без прогноза его нет', () => {
        expect(html).toContain(`<path d="${m.usualPath}" fill="var(--sf-usual)"`);
        const bare = { ...p, trajectory: p.trajectory.map(t => ({ ...t, balanceWithForecast: null })) };
        expect(land(bare, size)).not.toContain('fill="var(--sf-usual)"');
    });
    it('4. ниже нуля — вода', () => expect(html).toContain('data-layer="water"'));
    it('5. ниже НЗ — туман', () => expect(html).toContain('data-layer="mist"'));
    it('6. после конца срока — дымка', () => expect(html).toContain(`<rect x="${m.hazeX}" y="0"`));
    it('7. солнце — доход, которым кончается срок, справа', () => {
        expect(m.sun!.x).toBeGreaterThan(m.w / 2);
        expect(html).toContain(`cx="${m.sun!.x}" cy="${m.sun!.y}"`);
    });
    it('8. у солнца — имя дохода и дата (ANO-96)', () => expect(html).toContain('>Зарплата · 17 нояб.</text>'));
    it('9. доходы раньше — маленькие солнца без подписи', () => {
        expect(html.match(/data-layer="small-sun"/g)).toHaveLength(1);
        expect(html).not.toContain('Аванс');
    });
    it('10. точка «сегодня»', () => expect(html).toContain(`cx="${m.today.x}" cy="${m.today.y}" r="${m.today.r}" fill="var(--sf-dot)"`));
    it('11. кружок «самый низкий день»', () => expect(html).toContain(`cx="${m.low!.x}" cy="${m.low!.y}" r="${m.low!.r}"`));
    it('12. даты по оси: «сегодня» и последний день срока', () => {
        expect(m.labels.map(l => l.text)).toEqual(expect.arrayContaining(['сегодня', '16 нояб.']));
        for (const l of m.labels) expect(html).toContain(`>${l.text}</text>`);
    });
    it('13. выбранный день — пунктир и кольцо', () => {
        const d = m.points[1];
        expect(html).toMatch(new RegExp(`<line x1="${d.x}"[^>]*y2="${d.y}"[^>]*stroke-dasharray="3 3"`));
        expect(html).toContain(`<circle cx="${d.x}" cy="${d.y}"`);
    });
    it('14. нажатие на любой день открывает его', () => {
        expect(html.match(/role="button" tabindex="-1" aria-label="/g)).toHaveLength(m.points.length);
    });
    it('15. описание для чтения с экрана', () => {
        expect(html).toContain('aria-label="Остаток по дням: сегодня 48 800 ₽, самый низкий — -6 000 ₽, 15 нояб.; доход — Зарплата · 17 нояб."');
    });
    it('16. поверх всего — точка «впритык» и флажки (overlay)', () => {
        expect(html.lastIndexOf('role="button" tabindex="-1"')).toBeLessThan(html.indexOf('data-overlay'));
    });
    it('17. горы постоянные — не зависят от данных', () => {
        expect(art(land(pocket(40_000), size))).toBe(art(land(p, size)));
        expect(art(land(p, size))).toMatch(/<(polygon|path)/);
    });
    it('18. первый вход до вопроса о доходе: солнце пунктиром «доход», без имени', () => {
        const first = land(p, size, { dashedSun: true });
        expect(first).toContain('stroke-dasharray="3 5"');
        expect(first).toContain('>доход</text>');
        expect(first).not.toContain('Зарплата · 17 нояб.');
    });
    it('19. первый вход: платежи — флажки с суммой дня на обрывах', () => {
        const first = land(p, size, { overlay: mm => <PayFlags m={mm} data={p} /> });
        expect(first).toContain('data-flag="2026-11-13"');
        expect(first).toContain('-18 800');
    });
});

describe('опись: небо первого входа и шапка', () => {
    it('20. небо первого входа — пейзаж на 390 и на 1440', () => {
        const html = renderToStaticMarkup(<StartSky data={pocket()} step={3} onBack={() => {}} />);
        expect(html).toContain('viewBox="0 0 390 270"');
        expect(html).toContain('viewBox="0 0 1440 300"');
        expect(html).toContain('var(--sf-sky-top)');
    });

    const frame = (path: string) => renderToStaticMarkup(
        <StaticRouter location={path}><AppFrame onAdd={() => {}} onChanged={() => {}} refreshSignal={0}>экран</AppFrame></StaticRouter>);
    const mini = (html: string) => html.match(/<svg aria-hidden="true"[^>]*viewBox="0 0 \d+ 104"[\s\S]*?<\/svg>/)?.[0] ?? '';

    it('21. мини-пейзаж шапки — на всех экранах, кроме «Сегодня» и «Денег»: горы, без склона и солнца, не мешает нажатиям', () => {
        for (const path of ['/budget', '/funds']) {
            const svg = mini(frame(path));
            expect(svg).toContain('var(--sf-land-far)');
            expect(svg).toContain('pointer-events-none');
            expect(svg).not.toMatch(/sf-slope|sf-usual|sf-orb|sf-sun/);
        }
        expect(mini(frame('/'))).toBe('');
        // На «Деньгах» шапку заменяют горы счетов (решение 64, П6): мини-пейзажа нет.
        expect(mini(frame('/capital'))).toBe('');
    });

    it('22. мини-пейзаж — по всей ширине шапки', () => {
        expect(mini(frame('/budget'))).toMatch(/class="[^"]*inset-x-0[^"]*w-full/);
    });
});
