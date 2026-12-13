/**
 * «На годы вперёд» (срез 6, пп. 19–23; S6-YA, S6-YE, S6-X3). Разметка — на сервере, как frame.test.tsx; нажатия и лист
 * месяца проверяет стенд (Т27). Опись: Г1–Г9, П15, П16.
 */
import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import { YearsView, type Tried } from './Strategy';
import type { StrategyTimelineDto, StrategyTimelinePointDto } from '../types/api';

const render = (node: React.ReactNode) =>
    renderToStaticMarkup(<StaticRouter location="/strategy">{node}</StaticRouter>).replace(/[  ]/g, ' ');
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&nbsp;|\s+/g, ' ').trim();
const count = (html: string, attr: string) => html.split(attr).length - 1;

function point(yearMonth: string, phase: StrategyTimelinePointDto['phase'], balance: number, confirmed = balance): StrategyTimelinePointDto {
    return {
        yearMonth, phase, balance, income: 80_000, expense: 70_000, nettoFlow: 10_000,
        balanceConfirmed: confirmed, balanceLow: balance - 5_000, balanceHigh: balance + 5_000,
        capital: 1_420_000, assets: 5_000_000, liabilities: 3_600_000,
        breakdown: { incomeItems: [], expenseItems: [] },
    };
}

/** Ноябрь 2026 — сейчас; в марте и июле 2027 на картах меньше НЗ 20 000; по плану — на 30 000 больше. */
function timeline(forecast = true): StrategyTimelineDto {
    const points = [point('2026-10', 'PAST', 30_000), point('2026-11', 'CURRENT', 40_000, forecast ? 70_000 : 40_000)];
    for (let k = 1; k <= 36; k++) {
        const m = 11 + k;
        const ym = `${2026 + Math.floor((m - 1) / 12)}-${String(((m - 1) % 12) + 1).padStart(2, '0')}`;
        const balance = ym === '2027-03' ? 9_000 : ym === '2027-07' ? 14_000 : 40_000;
        points.push({ ...point(ym, 'FUTURE', balance, forecast ? balance + 30_000 : balance), capital: 1_420_000 + k * 10_000 });
    }
    return { firstActivityMonth: '2026-01', currentMonth: '2026-11', horizonEnd: '2029-11', predictionWindowMonths: 6, fanEnabled: forecast, points };
}

const TRIED: Tried = { names: ['Телефон'], deltas: [[{ monthIndex: 2, accountDelta: -30_000, capitalDelta: -30_000 }]] };

describe('«На годы вперёд» — год (Т25)', () => {
    const html = render(<YearsView timeline={timeline()} nz={20_000} threshold={null} tried={null} />);

    it('«Год · 3 года», фразы, капитал и «на картах на конец месяца»', () => {
        expect(html).toContain('aria-label="На сколько вперёд"');
        expect(text(html)).toContain('Через год капитал — около 1 540 000: +120 000.');
        expect(text(html)).toContain('Самый низкий остаток — март, 9 000: ниже НЗ.');
        expect(text(html)).toContain('На картах на конец месяца');
        expect(text(html)).toContain('Капитал');
    });

    it('двенадцать столбиков; ниже НЗ — песком, два месяца; линия НЗ с подписью', () => {
        expect(count(html, 'data-bar')).toBe(12);
        expect(count(html, 'data-low')).toBe(2);
        expect(html).toContain('data-nz');
        expect(text(html)).toContain('НЗ 20 000');
        expect(html).toContain('aria-label="март: на картах 9 000, ниже НЗ"');
    });

    it('разброс серым — когда истории хватает; красного нет', () => {
        expect(html).toContain('data-fan');
        expect(text(html)).toContain('Серым — разброс прогноза');
        expect(html).not.toMatch(/#ef4444|red-|sf-error|color-danger/);
    });

    it('месяц любого графика — кнопка листа месяца: тринадцать на капитале (с текущим) и двенадцать столбиков', () => {
        expect(count(html, 'aria-label="Этот месяц: капитал')).toBe(1);
        expect(count(html, ': капитал ')).toBe(13);
        expect(count(html, ': на картах ')).toBe(12);
    });

    it('имя графика — у SVG, кнопки месяцев — не внутри role="img": иначе диктор их не видит', () => {
        expect(html).toMatch(/<svg[^>]*role="img"[^>]*aria-label="Капитал по месяцам/);
        expect(html).not.toMatch(/<div[^>]*role="img"/);
    });

    it('примеренного нет — пунктира нет', () => {
        expect(html).not.toContain('data-tried');
        expect(html).not.toContain('с примеркой');
    });

    it('«Капитал не ниже» не задан — ни линии, ни песка на капитале', () => {
        expect(html).not.toContain('data-threshold');
        expect(html).not.toContain('data-below');
    });

    it('чип «Только план» — выключен', () => {
        expect(html).toMatch(/aria-pressed="false"[^>]*>Только план, без обычных трат/);
    });
});

describe('НЗ не задан', () => {
    it('линии НЗ нет, песок — только ниже нуля', () => {
        const t = timeline();
        t.points.find(p => p.yearMonth === '2027-05')!.balance = -1_000;
        const html = render(<YearsView timeline={t} nz={0} threshold={null} tried={null} />);
        expect(html).not.toContain('data-nz');
        expect(count(html, 'data-low')).toBe(1);
    });
});

describe('три года (Т26)', () => {
    it('те же графики на 36 месяцев; фраза — «через 3 года»', () => {
        const html = render(<YearsView timeline={timeline()} nz={20_000} threshold={null} tried={null} initialSpan="three" />);
        expect(count(html, 'data-bar')).toBe(36);
        expect(count(html, ': капитал ')).toBe(37);
        expect(text(html)).toContain('Через 3 года капитал — около 1 780 000: +360 000.');
    });
});

describe('«Капитал не ниже» (Т28)', () => {
    it('месяцы ниже порога — точкой песком, линия порога', () => {
        const html = render(<YearsView timeline={timeline()} nz={20_000} threshold={1_450_000} tried={null} />);
        expect(html).toContain('data-threshold');
        // сейчас 1 420 000, дальше по 10 000 в месяц: ниже 1 450 000 — сейчас, декабрь, январь
        expect(count(html, 'data-below')).toBe(3);
        expect(html).toContain('aria-label="январь: капитал 1 440 000, ниже порога"');
    });
});

describe('«Только план, без обычных трат» (Т29)', () => {
    const html = render(<YearsView timeline={timeline()} nz={20_000} threshold={null} tried={null} initialOnly />);

    it('числа — по плану: остаток выше, март уже не ниже НЗ; разброса нет', () => {
        expect(text(html)).toContain('Самый низкий остаток — март, 39 000.');
        expect(count(html, 'data-low')).toBe(0);
        expect(html).not.toContain('data-fan');
        expect(text(html)).not.toContain('Серым — разброс');
    });

    // Без прогноза будущий капитал выше на разницу остатков: по плану на 30 000 больше (#277).
    it('фраза о капитале — без прогноза: «если план не изменится»', () => {
        expect(text(html)).toContain('Через год капитал — около 1 570 000, если план не изменится.');
    });

    it('чип нажат', () => {
        expect(html).toMatch(/aria-pressed="true"[^>]*>Только план, без обычных трат/);
    });
});

describe('примеренное пунктиром (Т30)', () => {
    it('на капитале пунктир «с примеркой «Телефон»»', () => {
        const html = render(<YearsView timeline={timeline()} nz={20_000} threshold={null} tried={TRIED} />);
        expect(html).toContain('data-tried');
        expect(text(html)).toContain('с примеркой «Телефон»');
    });
});

describe('1440 (S6-X3)', () => {
    it('узкой колонки max-w-2xl нет: графики слева, фразы справа', () => {
        const app = readFileSync(new URL('../App.tsx', import.meta.url), 'utf8');
        expect(app).toMatch(/\[[^\]]*'\/strategy'[^\]]*\]\.includes\(path\) \? undefined : 'max-w-2xl mx-auto'/);
    });
});

describe('новый человек (Т31, S6-YE)', () => {
    const t = { ...timeline(false), fanEnabled: false };
    const html = render(<YearsView timeline={t} nz={0} threshold={null} tried={null} />);

    it('ответ по плану и «Пока считаю только по плану»', () => {
        expect(text(html)).toContain('Через год капитал — около 1 540 000, если план не изменится.');
        expect(text(html)).toContain('Сейчас 1 420 000 — с «Денег»: что есть минус что должен.');
        expect(text(html)).toContain('Пока считаю только по плану.');
        expect(text(html)).toContain('Обычные траты войдут в прогноз, когда наберётся 3 месяца записей.');
    });

    it('разброса нет, чипа «Только план» нет — считать без обычных трат нечего', () => {
        expect(html).not.toContain('data-fan');
        expect(text(html)).not.toContain('Только план, без обычных трат');
    });
});
