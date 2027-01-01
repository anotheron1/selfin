/**
 * «По месяцам» (срез 5, пп. 15–18; решения 68, 69; доски S5-P1, S5-P2, S5-X2, S5-X3). Разметка — на сервере, как
 * frame.test.tsx; нажатия проверяет стенд. Опись: функции 2, 14–18 «Итогов месяца» переехали сюда.
 */
import { describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import Months, { Bars, CategoryMonthsSheet, MonthsTable, WindowPlate, YearCells } from './Months';
import type { PlanHint } from '../lib/planHints';
import type { Category, FinancialEvent, MonthValue, MultiMonthReport, MultiMonthRow } from '../types/api';

// Лист — Radix Dialog на портале, на сервере не рисуется: подменён простым div, как в goals.test.tsx.
vi.mock('../components/FormSheet', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));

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
        const labels = [...html.matchAll(/<th scope="row"[^>]*>(?:<button[^>]*>)?(?:<span[^>]*>└<\/span>)?([^<]+)(?:<\/button>)?<\/th>/g)].map(m => m[1]);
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
        expect(html).toMatch(/└<\/span>Зарплата<\/button><\/th><td[^>]*><span class="[^"]*text-sf-accent">75 000/);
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

    // «Сегодня» — подставное: с января по май окно начинается в прошлом году и подписано короткими именами.
    it.each([
        ['2026-11-30', 'июнь – ноябрь 2026'],
        ['2027-01-02', 'авг. 2026 – янв. 2027'],
    ])('открывается на «6 мес» столбцами, окно кончается текущим месяцем (%s)', (today, title) => {
        vi.useFakeTimers({ now: new Date(`${today}T12:00:00`), toFake: ['Date'] });
        try {
            const at = render(<Months />);
            expect(at).toMatch(/checked="" value="6m"/);
            expect(at).toMatch(/checked="" value="bars"/);
            expect(text(at)).toContain(title);
            expect(text(at)).toContain('Загрузка...');
        } finally {
            vi.useRealTimers();
        }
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

/** П8.2 (спека 2026-12-18-p8-totals-design.md, раздел 4; доски P8-P1, P8-P2, P8-X2). Ноябрь идёт: прошедшие — сентябрь, октябрь. */
describe('П8.2: колонка «в среднем» (п. 4.3)', () => {
    const html = render(<MonthsTable report={REPORT} selected="2026-10" today="2026-11-19" />);
    const avg = (label: string) => html.match(new RegExp(`${label}(?:</button>)?</th>.*?<td data-avg[^>]*>([^<]+)</td>`))?.[1];

    it('последняя колонка — среднее записанного за прошедшие месяцы, до сотен; плана под ним нет', () => {
        expect(html).toContain('>в среднем</th>');
        // (63 100 + 72 850) / 2 = 67 975 → 68 000; (2 900 + 3 650) / 2 = 3 275 → 3 300; идущий ноябрь не считается.
        expect(avg('Расходы')).toBe('68 000');
        expect(avg('Кафе и доставка')).toBe('3 300');
        expect(avg('Доходы минус расходы')).toBe('10 000');
        expect(html.match(/<td data-avg/g)).toHaveLength(REPORT.rows.length);
    });

    it('у «Куплено частями» — прочерк: разовая покупка в среднем не говорит, сколько уходит', () => {
        expect(avg('Куплено частями')).toBe('—');
    });

    it('среднее — обычным цветом, не цветом дохода', () => {
        expect(html.match(/text-sf-accent">/g)).toHaveLength(8);
    });

    it('подпись — о средних и о нажатии на категорию', () => {
        expect(text(html)).toContain('В клетке — записано, под ним — по плану; «в среднем» — за месяцы окна. Нажми на категорию — она по месяцам.');
    });

    it('прошедших месяцев в окне нет — колонки нет', () => {
        const ahead = render(<MonthsTable report={REPORT} selected="2026-10" today="2026-08-10" />);
        expect(ahead).not.toContain('в среднем');
        expect(ahead).not.toContain('data-avg');
    });

    it('строка категории — кнопка листа, итоги — нет (п. 4.4)', () => {
        expect(html.match(/<button type="button"[^>]*aria-haspopup="dialog"/g)).toHaveLength(3);
        expect(html).toMatch(/<button[^>]*><span class="mr-1 text-sf-muted">└<\/span>Продукты<\/button>/);
        expect(html).not.toMatch(/<button[^>]*>Расходы/);
    });
});

describe('П8.2: линия «на картах на конец месяца» (п. 4.2)', () => {
    const html = render(<Bars report={REPORT} selected="2026-10" cards={[40000, 46200, 48800, null]} />);

    it('точка у каждого месяца с остатком, отрезок — к следующему; впереди точки нет', () => {
        expect(html.match(/data-cards="/g)).toHaveLength(3);
        expect(html.match(/data-cards-line/g)).toHaveLength(2);
        const dec = html.slice(html.indexOf('href="/analytics?month=2026-12"'));
        expect(dec).not.toContain('data-cards');
    });

    it('число — у выбранного месяца; диктору — в имени месяца', () => {
        expect(text(html)).toContain('46 200');
        expect(text(html)).not.toContain('40 000');
        expect(html).toContain('aria-label="октябрь 2026: ушло 72 850, по плану 61 600, пришло 81 000, на картах 46 200"');
    });

    it('шкала — общая со столбцами: остаток выше трат сжимает столбцы; ниже нуля — на нуле', () => {
        const high = render(<Bars report={REPORT} selected="2026-10" cards={[162000, -500, null, null]} />);
        expect(high).toMatch(/data-cards[^>]*style="bottom:100%"/);
        expect(high).toMatch(/data-in[^>]*style="bottom:50%"/);
        expect(high).toMatch(/data-cards[^>]*style="bottom:0%"/);
    });
});

describe('П8.2: три фразы окна (п. 4.1)', () => {
    /** Текст плашки: строки — через пробел, внутри строки разметка пробелов не добавляет. */
    const flat = (html: string) => html.replace(/<\/(p|h2)>/g, ' ').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
    const cards = new Map([['2026-09', 40000], ['2026-10', 46200], ['2026-11', 48800]]);

    it('средние, больше и меньше, на картах — о прошедших месяцах; идущий месяц в окне — «сейчас»', () => {
        const html = flat(render(<WindowPlate report={REPORT} today="2026-11-19" cards={cards} />));
        // Пришло (75 000 + 81 000) / 2 = 78 000; ушло 67 975 → 68 000; отложено 10 000.
        expect(html).toBe('Сентябрь — декабрь В месяц в среднем пришло 78 000 ₽, ушло 68 000 ₽, отложено 10 000 ₽. '
            + 'Больше всего ушло в октябре — 72 850, меньше всего в сентябре — 63 100. '
            + 'На картах сейчас — 48 800, в конце сентября было 40 000.');
    });

    it('без переводов в копилки — «пришло … и ушло …»; без остатков — без третьей фразы', () => {
        const none = { ...REPORT, rows: REPORT.rows.filter(r => r.type !== 'TOTAL_FUND_TRANSFER') };
        expect(flat(render(<WindowPlate report={none} today="2026-11-19" cards={new Map()} />)))
            .toBe('Сентябрь — декабрь В месяц в среднем пришло 78 000 ₽ и ушло 68 000 ₽. Больше всего ушло в октябре — 72 850, меньше всего в сентябре — 63 100.');
    });

    it('прошедших месяцев нет — плашки нет', () => {
        expect(render(<WindowPlate report={REPORT} today="2026-08-10" cards={cards} />)).toBe('');
        // Окно целиком до первой строки: бэк отдаёт месяцы с первой строки человека — отчёт пуст (спека, раздел 6).
        expect(render(<WindowPlate report={{ months: [], rows: [] }} today="2026-11-19" cards={cards} />)).toBe('');
    });
});

describe('П8.2: лист категории по месяцам (п. 4.4)', () => {
    const food = REPORT.rows.find(r => r.label === 'Продукты')!;
    const category: Category = { id: 'cat-1', name: 'Продукты', type: 'EXPENSE', priority: 'MEDIUM', isSystem: false,
        forecastEnabled: true, primaryIncome: false, systemKind: null };
    const html = render(<CategoryMonthsSheet row={food} report={REPORT} selected="2026-11" today="2026-11-19" category={category} onClose={() => {}} />);

    it('заголовок — категория, вид и окно; фраза средних за прошедшие месяцы', () => {
        // (16 100 + 17 300) / 2 = 16 700, план 15 000; последний прошедший — октябрь.
        expect(text(html)).toMatch(/^Продукты ожидание · сентябрь — декабрь В месяц в среднем 16 700 ₽ — по плану 15 000\. В октябре — 17 300\./);
    });

    it('столбцы — цветом вида; линия «по плану» — средним планом', () => {
        expect(html.match(/data-bar="/g)).toHaveLength(2);
        expect(html).toContain('var(--sf-kind-ozh)');
        expect(text(html)).toContain('по плану 15 000 сент.');
    });

    it('месяцы свежими сверху — «Итоги» месяца с листом категории; «Открыть в журнале»', () => {
        const links = [...html.matchAll(/href="([^"]+)"/g)].map(m => m[1].replace(/&amp;/g, '&'));
        const cat = encodeURIComponent('Продукты');
        expect(links).toEqual([`/analytics?month=2026-10&category=${cat}`, `/analytics?month=2026-09&category=${cat}`,
            '/budget?category=cat-1&month=2026-11']);
        expect(text(html)).toContain('Октябрь по плану 15 000 17 300 ₽ Сентябрь по плану 15 000 16 100 ₽ Открыть в журнале');
    });

    it('без подсказки — ни строки подсказки, ни линии «обычно»', () => {
        expect(html).not.toContain('data-usual');
        expect(text(html)).not.toMatch(/обычно|Поставить/);
    });

    it('без категории в списке — без журнала и без вида', () => {
        const bare = render(<CategoryMonthsSheet row={food} report={REPORT} selected="2026-11" today="2026-11-19" category={undefined} onClose={() => {}} />);
        expect(text(bare)).toMatch(/^Продукты сентябрь — декабрь/);
        expect(bare).not.toContain('/budget');
    });

    it('доход — «доход», столбцы цветом дохода', () => {
        const salary = REPORT.rows.find(r => r.label === 'Зарплата')!;
        const inc = render(<CategoryMonthsSheet row={salary} report={REPORT} selected="2026-11" today="2026-11-19" category={undefined} onClose={() => {}} />);
        expect(text(inc)).toMatch(/^Зарплата доход · /);
        expect(inc).toContain('var(--sf-accent)');
    });
});

describe('П8.2: подсказка к плану в листе категории (п. 4.4, из П8.1)', () => {
    const food = REPORT.rows.find(r => r.label === 'Продукты')!;
    const hint: PlanHint = { category: 'Продукты', categoryId: 'cat-1', row: { recurringFrequency: 'MONTHLY' } as FinancialEvent, current: 15000,
        usual: { avg: 18000, months: [{ month: '2026-07', amount: 17500 }, { month: '2026-08', amount: 18000 }, { month: '2026-09', amount: 18500 }] },
        amount: 18000, gap: 3000 };
    const html = render(<CategoryMonthsSheet row={food} report={REPORT} selected="2026-11" today="2026-11-19" category={undefined}
        hint={hint} onPut={() => {}} onClose={() => {}} />);

    it('та же строка, что в «Плане на …»: «обычно ~… по плану …» и «Поставить …» — под столбцами, до месяцев', () => {
        expect(text(html)).toMatch(/сент\. окт\. нояб\. дек\. Продукты обычно ~18 000, по плану 15 000 Поставить 18 000 Октябрь/);
    });

    it('линия «обычно ~18 000 — июль — сентябрь» — в общей шкале со столбцами и планом', () => {
        expect(text(html)).toContain('обычно ~18 000 — июль — сентябрь');
        // В окне сентябрь — декабрь месяцев «обычно» нет — с годом.
        expect(text(html)).toContain('обычно ~18 000 — июль — сентябрь 2026');
        // Подписи линий — над столбцами; диктору — в описании графика.
        expect(html).toMatch(/data-usual[^>]*class="[^"]*z-\[1\]/);
        expect(html).toMatch(/data-plan[^>]*class="[^"]*z-\[1\]/);
        expect(html).toMatch(/aria-label="Продукты по месяцам: [^"]*; обычно ~18 000 — июль — сентябрь 2026"/);
        // 18 000 — выше всех столбцов (17 300) и плана (15 000): линия — верх шкалы.
        expect(html).toMatch(/data-usual[^>]*style="bottom:100%"/);
    });

    it('читается из П8.1 с экраном и после записи, не прочлась — её нет; «Поставить» открывает тот же лист P8-S1', async () => {
        const src = (await import('node:fs')).readFileSync(new URL('./Months.tsx', import.meta.url), 'utf8');
        expect(src).toContain('Promise.all([loadPlanHints(today), loadHints().catch(() => null)])');
        expect(src).toMatch(/\[today, refreshSignal, again\]\);/);
        expect(src).toContain('() => { if (live) setPlan(null); });');
        expect(src).not.toContain('sheetOpen');
        // С экраном, а не с листом: перед чтением условий нет.
        expect(src).toMatch(/let live = true;\n {8}Promise\.all\(\[loadPlanHints\(today\)/);
        expect(src).toContain('hint={sheetHint(plan, openRow)} onPut={setPutting}');
        expect(src).toContain('<PutSheet hint={putting} ahead={plan.ahead} today={today} onClose={() => setPutting(null)} />');
    });
});
