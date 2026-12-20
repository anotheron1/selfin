/**
 * «По месяцам» (срез 5, пп. 15–18; решения 68, 69; доски S5-P1, S5-P2, S5-X2, S5-X3). Разметка — на сервере, как
 * frame.test.tsx; нажатия проверяет стенд. Опись: функции 2, 14–18 «Итогов месяца» переехали сюда.
 */
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import Months, { Bars, MonthsTable, YearCells } from './Months';
import type { MonthValue, MultiMonthReport, MultiMonthRow } from '../types/api';

const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&nbsp;|\s+/g, ' ').trim();
/** Суммы — с неразрывным пробелом (fmtNum); в проверках разметки — обычный. */
const render = (node: React.ReactNode) =>
    renderToStaticMarkup(<StaticRouter location="/months">{node}</StaticRouter>).replace(/ /g, ' ');

const MONTHS = ['2026-09', '2026-10', '2026-11', '2026-12'];
const vals = (actual: (number | null)[], planned: number[]): MonthValue[] =>
    MONTHS.map((month, i) => ({ month, actual: actual[i], planned: planned[i] }));
const row = (type: MultiMonthRow['type'], label: string, actual: (number | null)[], planned: number[],
    categoryType: MultiMonthRow['categoryType'] = null): MultiMonthRow => ({ type, label, categoryType, values: vals(actual, planned) });

/** Записи начались в сентябре; ноябрь идёт, декабрь впереди — только план. */
const REPORT: MultiMonthReport = {
    months: MONTHS,
    rows: [
        row('TOTAL_INCOME', 'Доходы', [75000, 81000, null, null], [75000, 75000, 75000, 75000]),
        row('CATEGORY', 'Зарплата', [75000, 81000, null, null], [75000, 75000, 75000, 75000], 'INCOME'),
        row('TOTAL_EXPENSE', 'Расходы', [63100, 72850, 7740, null], [61000, 61600, 60000, 60000]),
        row('CATEGORY', 'Кафе и доставка', [2900, 3650, 1200, null], [3000, 3000, 3000, 3000], 'EXPENSE'),
        row('CATEGORY', 'Продукты', [16100, 17300, null, null], [15000, 15000, 15000, 15000], 'EXPENSE'),
        row('TOTAL_FUND_TRANSFER', 'Накопление', [10000, 10000, null, null], [8000, 8000, 8000, 8000]),
        row('TOTAL_CREDIT', 'Куплено в кредит', [null, 64000, null, null], [0, 0, 0, 0]),
        row('BALANCE', 'Доходы минус расходы', [11900, 8150, -7740, null], [14000, 13400, 15000, 15000]),
    ],
};

describe('таблица (п. 18)', () => {
    const html = render(<MonthsTable report={REPORT} selected="2026-10" />);

    it('те же строки, что были, и «Куплено частями» (подпись сервера — «в кредит») — после «Накопления»', () => {
        const labels = [...html.matchAll(/<th scope="row"[^>]*>(?:<span[^>]*>└<\/span>)?([^<]+)<\/th>/g)].map(m => m[1]);
        expect(labels).toEqual(['Доходы', 'Зарплата', 'Расходы', 'Кафе и доставка', 'Продукты', 'Накопление', 'Куплено частями', 'Доходы минус расходы']);
    });

    it('в клетке — записано крупно, план мелко; без записи — прочерк и план', () => {
        expect(text(html)).toContain('Расходы 63 100 61 000 72 850 61 600 7 740 60 000 — 60 000');
    });

    it('«Куплено частями» — без плана: отметки «частями» у строки плана не бывает', () => {
        expect(text(html)).toContain('Куплено частями — 64 000 — — Доходы минус расходы');
    });

    it('доход — цветом дохода; «Доходы минус расходы» — обычным, минус — знаком (Р4, правило 12)', () => {
        // «Доходы» и «Зарплата» — по четыре месяца; больше цвета дохода в таблице нет.
        expect(html.match(/text-sf-accent">/g)).toHaveLength(8);
        expect(html).toMatch(/└<\/span>Зарплата<\/th><td[^>]*><span class="[^"]*text-sf-accent">75 000/);
        expect(html).not.toMatch(/text-sf-accent">8 150/);
        expect(text(html)).toContain('−7 740');
    });

    it('колонка статей закреплена; заголовок месяца — его итоги, выбранный выделен', () => {
        expect(html.match(/sticky left-0/g)?.length).toBe(REPORT.rows.length + 1);
        expect(html).toContain('<a class="font-semibold text-sf-ink" href="/analytics?month=2026-10">окт.</a>');
        expect(html).toContain('<a class="text-sf-muted" href="/analytics?month=2026-09">сент.</a>');
    });
});

describe('столбцы (п. 16)', () => {
    const html = render(<Bars report={REPORT} selected="2026-10" />);

    it('месяц — ссылка на его итоги, по одной на месяц', () => {
        expect([...html.matchAll(/href="([^"]+)"/g)].map(m => m[1])).toEqual(MONTHS.map(m => `/analytics?month=${m}`));
        expect(html).toContain('aria-label="октябрь 2026: ушло 72 850, по плану 61 600, пришло 81 000"');
    });

    it('высота — от самого большого из трёх во всём окне: пришло 81 000 — верх', () => {
        expect(html).toMatch(/data-in[^>]*style="bottom:100%"/);
        expect(html).toMatch(/data-out[^>]*style="height:89\.9\d*%"/);
    });

    it('сумма «ушло» на 390 — только у выбранного месяца, у остальных — на 1440', () => {
        const labels = [...html.matchAll(/<span class="([^"]*whitespace-nowrap[^"]*)"[^>]*>([^<]+)<\/span>/g)];
        expect(labels.map(m => [m[2], m[1].includes('hidden')])).toEqual([['63 100', true], ['72 850', false], ['7 740', true]]);
    });

    it('двенадцать месяцев на 390 — буквой, на 1440 — словом; шесть — словом везде', () => {
        const year = Array.from({ length: 12 }, (_, i) => `2026-${String(i + 1).padStart(2, '0')}`);
        const full: MultiMonthReport = { months: year, rows: [{ type: 'TOTAL_EXPENSE', label: 'Расходы', categoryType: null,
            values: year.map(month => ({ month, planned: 1000, actual: 900 })) }] };
        const twelve = render(<Bars report={full} selected="2026-10" />);
        expect(twelve).toContain('<span class="lg:hidden">Ф</span><span class="hidden lg:inline">февр.</span>');
        expect(html).not.toContain('lg:hidden">С');
        expect(text(html)).toMatch(/сент\. .*окт\. .*нояб\. .*дек\./);
    });

    it('у месяца впереди — только план, без столбца и кружка', () => {
        const dec = html.slice(html.indexOf('href="/analytics?month=2026-12"'));
        expect(dec).toContain('data-plan');
        expect(dec).not.toContain('data-out');
        expect(dec).not.toContain('data-in');
    });
});

describe('«Год» клетками (п. 16)', () => {
    const html = render(<YearCells report={REPORT} selected="2026-10" today="2026-11-30" before="сентября" />);
    const cells = (label: string) => [...html.matchAll(new RegExp(`<a[^>]*aria-label="${label}, [^"]+"[^>]*>`, 'g'))].map(m => m[0]);

    it('строки — «Ушло всего» и категории расходов, доходов нет', () => {
        expect(text(html)).toMatch(/^С сент\. О окт\. Н нояб\. Д дек\. Ушло всего Кафе и доставка Продукты/);
        expect(html).not.toContain('Зарплата');
    });

    it('клетка — итоги месяца с категорией; у «Ушло всего» — без категории', () => {
        expect(cells('Продукты')[1]).toContain('href="/analytics?month=2026-10&amp;category=%D0%9F%D1%80%D0%BE%D0%B4%D1%83%D0%BA%D1%82%D1%8B"');
        expect(cells('Ушло всего')[0]).toContain('href="/analytics?month=2026-09"');
        expect(cells('Расходы')).toEqual([]);
    });

    it('ступени по строке; идущий обведён, впереди — пунктиром; без записей — пустая', () => {
        const kafe = cells('Кафе и доставка');
        expect(kafe[0]).toContain('var(--sf-cell-1)');
        expect(kafe[1]).toContain('var(--sf-cell-5)');
        expect(kafe[2]).toMatch(/inset_0_0_0_1\.5px_var\(--sf-accent\)[^>]*var\(--sf-cell-1\)/);
        expect(kafe[3]).toContain('border-dashed');
        expect(kafe[3]).not.toContain('--sf-cell');
        expect(cells('Продукты')[2]).toMatch(/bg-sf-chip/);
    });

    it('диктору — сумма словами: ступень видна только цветом', () => {
        expect(cells('Кафе и доставка')[1]).toContain('aria-label="Кафе и доставка, октябрь 2026 — 3 650"');
        expect(cells('Продукты')[2]).toContain('aria-label="Продукты, ноябрь 2026 — записей нет"');
        expect(cells('Продукты')[3]).toContain('aria-label="Продукты, декабрь 2026 — впереди"');
    });

    it('подписи и месяцы до первой записи', () => {
        expect(text(html)).toContain('в строке: меньше больше месяц идёт впереди Нажми на клетку — итоги этой категории за тот месяц. До сентября записей нет — колонок нет.');
        const fromStart = render(<YearCells report={REPORT} selected="2026-10" today="2026-11-30" before={null} />);
        expect(text(fromStart)).toMatch(/за тот месяц\.$/);
    });
});

describe('экран', () => {
    const html = render(<Months />);

    it('открывается на «6 мес» столбцами, окно кончается текущим месяцем', () => {
        expect(html).toMatch(/checked="" value="6m"/);
        expect(html).toMatch(/checked="" value="bars"/);
        const now = new Date();
        const end = now.toLocaleDateString('ru-RU', { month: 'long' });
        expect(text(html)).toContain(`${end} ${now.getFullYear()}`);
        expect(text(html)).toContain('Загрузка...');
    });

    it('опись: период «3 мес · 6 мес · Год» и два вида (функция 2, решение 69)', () => {
        expect(text(html)).toMatch(/^3 мес 6 мес Год Столбцами Клетками/);
    });

    it('периоды и таблица ушли из «Итогов месяца» — экран про один месяц (решение 68)', async () => {
        const src = (await import('node:fs')).readFileSync(new URL('./Analytics.tsx', import.meta.url), 'utf8');
        // Отчёт по месяцам «Итоги» с П8 читают — за три месяца до этого, ради «обычно ~» (спека П8, 3.3); периодов нет.
        expect(src).not.toMatch(/Preset|AnalyticsRow|12 мес/);
        // Сторож по исходнику: экран не рендерится без браузера. Месяц — из адреса, в запрос — его первое число,
        // прежние суммы сбрасываются до ответа (ревью PR 2).
        expect(src).toContain("const month = monthParam(params.get('month')) ?? current;");
        // С PR 3 — отчёт вместе с месяцем, к которому прочитан: чужой месяц не рисуется под новым заголовком.
        expect(src).toContain('fetchAnalyticsReport(`${month}-01`)');
        expect(src).toContain('const data = loaded?.month === month ? loaded : null;');
    });

    it('перечитывается после записи и по «Повторить» (ревью PR 2)', async () => {
        const src = (await import('node:fs')).readFileSync(new URL('./Months.tsx', import.meta.url), 'utf8');
        expect(src).toMatch(/window\.addEventListener\(CHANGED, reload\)/);
        expect(src).toMatch(/\[startDate, endDate, window_, refreshSignal, again\]\);/);
        expect(src).toMatch(/onClick=\{\(\) => \{ setFailed\(null\); setAgain\(n => n \+ 1\); \}\}>Повторить</);
        const app = (await import('node:fs')).readFileSync(new URL('../App.tsx', import.meta.url), 'utf8');
        expect(app).toContain('<Months refreshSignal={refreshKey} />');
    });
});
