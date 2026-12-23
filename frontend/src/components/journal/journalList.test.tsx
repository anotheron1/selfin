/**
 * Журнал на деталях системы (срез 3, п. 6; доски Zh2-J8, Zh2-J8b, S3-F7): порядок дней, план блоком «по плану» над
 * записями, «Впереди», «Оплачено | своё»; кромки слева нет. Сводка месяца, «Последний факт», справка, «нет факта»
 * и «+ записать факт» ушли (решения 8 и 51) — сторож по исходнику страницы.
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { FinancialEvent } from '../../types/api';
import { journalView } from '../../lib/journalSections';
import JournalList, { iconOf } from './JournalList';
import type { JournalOpen } from '../../lib/screenSync';

const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: 'e', date: '2026-11-12', categoryId: 'c', categoryName: 'Жильё и быт', type: 'EXPENSE', plannedAmount: null,
    factAmount: null, status: 'PLANNED', priority: 'HIGH', description: null, rawInput: null,
    createdAt: '2026-11-01T09:00:00', eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0,
    linkedFactsAmount: null, parentPlanDescription: null, ...over,
});

const TODAY = '2026-11-12';
const EVENTS = [
    ev({ id: 'rent', description: 'Аренда', plannedAmount: 25000 }),
    ev({ id: 'cafe', eventKind: 'FACT', priority: 'MEDIUM', description: 'Кофе', categoryName: 'Кафе и доставка', factAmount: 250, createdAt: '2026-11-12T12:00:00' }),
    ev({ id: 'taxi', eventKind: 'FACT', date: '2026-11-11', priority: 'MEDIUM', description: 'Такси', categoryName: 'Транспорт', factAmount: 540 }),
    ev({ id: 'salary', date: '2026-11-25', type: 'INCOME', description: 'Зарплата', categoryName: 'Зарплата', plannedAmount: 80000 }),
    ev({ id: 'phone', date: '2026-11-15', description: 'Связь', categoryName: 'Связь и подписки', plannedAmount: 800 }),
    ev({ id: 'wish', date: '2026-11-28', priority: 'LOW', description: 'Наушники', categoryName: 'Покупки', plannedAmount: 6000 }),
    ev({ id: 'old', eventKind: 'FACT', date: '2026-11-05', priority: 'MEDIUM', description: 'Пятёрочка', categoryName: 'Продукты', factAmount: 1200 }),
    ev({ id: 'income', date: '2026-11-10', type: 'INCOME', description: 'Аванс', categoryName: 'Зарплата', plannedAmount: 30000 }),
];

const AHEAD: JournalOpen = { ahead: true, weeks: {} };
const render = (opened?: JournalOpen, openDate?: string) => renderToStaticMarkup(
    <JournalList view={journalView(EVENTS, 2026, 10, TODAY)} allowedToday={TODAY} anchorDate={null} opened={opened}
        openDate={openDate}
        busy={() => false} failed={() => false} stale={() => false} handlers={{
            onRow: () => {}, onPaid: () => {}, onOwn: () => {}, onCycle: () => {}, onRefresh: () => {},
        }} />);
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').replace(/ /g, ' ');
const order = (html: string, words: string[]) => words.map((w) => text(html).indexOf(w));

describe('журнал по дням', () => {
    it('лента сверху с точкой «Сегодня», дальше дни — свежий первым, прошлая неделя свёрнута', () => {
        const at = order(render(), ['Брони и планы в ноябре · 5', 'чт 12 · Сегодня', 'Сегодня, 12 нояб., чт', 'Вчера, 11 нояб., ср', '2–8 нояб.']);
        expect(at.every((i) => i >= 0)).toBe(true);
        expect([...at].sort((a, b) => a - b)).toEqual(at);
        expect(text(render())).not.toContain('Пятёрочка');
        expect(text(render())).toContain('2–8 нояб. 1 запись');
        expect(text(render())).toContain('1 нояб. Нет записей');
    });

    it('свёрнутый список — строкой; явная дата раскрывает только выбранный день', () => {
        expect(text(render({ ahead: false, weeks: {} }))).toContain('Аванс 10-го, Аренда 12-го, Связь 15-го, Зарплата 25-го, Наушники 28-го');
        const open = text(render(AHEAD, '2026-11-25'));
        expect(open).toContain('Зарплата +80 000 ₽ 25 нояб., ср · бронь своё');
        expect(open).not.toContain('Наушники 6 000 ₽');
    });

    it('в дне — «по плану» над записями; у брони с наступившей датой — «Оплачено | своё», у дохода — «Получено»', () => {
        const t = text(render());
        expect(order(t, ['Аренда', 'Кофе'])).toEqual([...order(t, ['Аренда', 'Кофе'])].sort((a, b) => a - b));
        expect(t).toContain('Аренда 25 000 ₽ сегодня · бронь Оплачено своё');
        expect(text(render(AHEAD, '2026-11-10'))).toContain('Аванс +30 000 ₽ бронь Получено своё');
    });

    it('у плана без одного касания — только «своё»: запись к нему не теряется (было «+ записать факт»)', () => {
        const open = text(render(AHEAD, '2026-11-28'));
        expect(open).toContain('Наушники 6 000 ₽ 28 нояб., сб · хотелка своё');
        expect(open).not.toContain('Наушники 6 000 ₽ 28 нояб., сб · хотелка Оплачено');
    });

    it('кромки слева нет; кружок вида — деталь системы', () => {
        const html = render(AHEAD);
        expect(html).not.toMatch(/border-left|borderLeft|border-l-/);
        expect(html).toContain('Вид: бронь. Нажми — сменить');
    });

    it('имя удалённой взяла живая (ANO-268) — у прежних записей значок тот же', () => {
        const icon = (categoryName: string) => iconOf(ev({ categoryName }));
        expect(icon('Кафе и доставка')).not.toBe(icon('Своя'));
        expect(icon('Кафе и доставка (в архиве)')).toBe(icon('Кафе и доставка'));
        expect(icon('Кафе и доставка 2 (в архиве)')).toBe(icon('Кафе и доставка'));
    });
});

describe('сторож: что ушло с экрана журнала (решения 8, 51)', () => {
    const page = readFileSync(resolve(__dirname, '../../pages/Budget.tsx'), 'utf8')
        + readFileSync(resolve(__dirname, './JournalList.tsx'), 'utf8');

    it.each([
        ['сводка месяца', /totalPlannedIncome|totalFactExpense|Доходы|Расходы/],
        ['«Последний факт»', /Последний факт|lastFact/],
        ['справка «Как устроен журнал»', /HelpDialog|Как устроен журнал/],
        ['«нет факта»', /нет факта/],
        ['«+ записать факт»', /записать факт/],
        ['кромка слева', /borderLeft|border-left/],
    ])('%s', (_name, pattern) => {
        expect(page).not.toMatch(pattern);
    });
});

describe('раскрытое — как было (ревью Codex на #232)', () => {
    it('запомненные разделы раскрыты сразу: прошлая неделя и «Впереди»', () => {
        const html = text(render({ ahead: true, weeks: { '2–8 нояб.': true }, date: '2026-11-25' }));
        expect(html).toContain('Пятёрочка');
        expect(html).toContain('Зарплата');
    });

    it('у строк «Впереди» — дата: «Открыть день в журнале» находит будущий день', () => {
        const html = render(AHEAD, '2026-11-25');
        expect(html).toContain('data-date="2026-11-25"');
        expect(html).toContain('data-ahead');
    });
});

describe('сторож: раскрытое и будущий день на странице', () => {
    const list = readFileSync(resolve(__dirname, './JournalList.tsx'), 'utf8');
    const page = readFileSync(resolve(__dirname, '../../pages/Budget.tsx'), 'utf8');

    it('журнал сообщает, что раскрыто, — страница это запоминает', () => {
        expect(list).toContain('onOpened?.({ ahead, weeks: toggled, date: selectedDate, railScroll: rail.current?.scrollLeft ?? 0 });');
        expect(page).toContain('saveJournalPosition(sessionStore(), { year, month, scroll: window.scrollY, open: openNow.current })');
        expect(page).toContain('const onOpened = useCallback((o: JournalOpen) => { openNow.current = o; savePosition(); }');
    });

    it('возврат — запомненное раскрытие; будущий день из ?date= — «Впереди» раскрыто', () => {
        expect(page).toContain('const restoredOpen = saved && saved.year === year && saved.month === month ? saved.open : undefined;');
        expect(page).toContain('ahead: true, weeks: restoredOpen?.weeks ?? {}, date: target.iso');
        expect(list).toContain("initial?.railScroll != null && !openDate");
    });

    it('расстановка: день, строка «Впереди», для будущего — «Впереди», для прошлого — неделя', () => {
        expect(page).toContain('?? document.querySelector<HTMLElement>(`[data-date="${target.iso}"]`)');
        expect(page).toContain("?? (target.iso > today ? document.querySelector<HTMLElement>('[data-ahead]') : week)");
    });

    it('цель встаёт под липкой строкой месяца, а не за ней', () => {
        expect(page).toContain("const cover = top && getComputedStyle(top).position === 'sticky' ? top.offsetHeight : 0;");
        expect(page).toContain('window.scrollTo(0, el.getBoundingClientRect().top + window.scrollY - cover);');
        expect(page).toContain('<div ref={topRef} className="sticky top-0');
    });

    it('строка месяца закреплена и на 1440 (решение 73, п. 10)', () => {
        const top = page.match(/<div ref=\{topRef\} className="([^"]+)"/)![1];
        expect(top).toContain('sticky top-0');
        expect(top).not.toMatch(/lg:(static|relative)/);
    });
});

describe('сторож: граница сверки — свежая (ревью Codex на #232)', () => {
    const page = readFileSync(resolve(__dirname, '../../pages/Budget.tsx'), 'utf8');

    it('перемена — из этой вкладки или другой — перечитывает и журнал, и сверку', () => {
        expect(page).toContain('const reread = () => { load(true).catch(console.error); loadAnchor(); };');
        expect(page).toContain('useEffect(() => { loadAnchor(); }, [loadAnchor, refreshSignal]);');
    });
});

describe('сторож: смена месяца (стенд 19.11 — «‹» ронял экран)', () => {
    const page = readFileSync(resolve(__dirname, '../../pages/Budget.tsx'), 'utf8');

    it('вид считается только по событиям показанного месяца', () => {
        expect(page).toMatch(/const events = loaded\.key === shownKey \? loaded\.events : \[\];/);
        expect(page).toMatch(/const loading = fetching \|\| loaded\.key !== shownKey;/);
    });

    it('месяц не прочитался — словами и «обновить», а не вечная «Загрузка…» (ревью Codex на #232)', () => {
        expect(page).toContain("const failed = !fetching && failedKey === shownKey;");
        expect(page).toContain('if (keyNow.current === key) setFailedKey(key);');
        expect(page).toContain('Журнал не загрузился —');
        expect(page).toContain('onClick={() => { load().catch(console.error); }}');
    });

    it('поздний ответ прошлого месяца не перезаписывает новый', () => {
        expect(page).toMatch(/if \(keyNow\.current === key\) setLoaded\(\{ key, events: data, after: next, before: prior \}\);/);
    });
});

describe('знак суммы — по направлению денег (ANO-184)', () => {
    it('ушедшее — без знака, доход и возврат из копилки — «+»', () => {
        const html = renderToStaticMarkup(
            <JournalList view={journalView([
                ev({ id: 'out', eventKind: 'FACT', priority: 'MEDIUM', factAmount: 300, description: 'Расход' }),
                ev({ id: 'back', eventKind: 'FACT', type: 'FUND_TRANSFER', targetFundName: 'Отпуск', priority: 'MEDIUM', factAmount: -100 }),
                ev({ id: 'in', eventKind: 'FACT', type: 'INCOME', priority: 'MEDIUM', factAmount: 500, description: 'Возврат долга' }),
            ], 2026, 10, TODAY)} allowedToday={TODAY} anchorDate={null}
                busy={() => false} failed={() => false} stale={() => false} handlers={{
                    onRow: () => {}, onPaid: () => {}, onOwn: () => {}, onCycle: () => {}, onRefresh: () => {},
                }} />);
        const t = text(html);
        expect(t).toContain('Расход 300 ₽ Жильё и быт');
        expect(t).toContain('Отпуск +100 ₽ Накопление · из копилки');
        expect(t).toContain('Возврат долга +500 ₽ Жильё и быт');
    });
});

describe('«Оплачено» и сверка остатка', () => {
    it('бронь раньше сверки — «Оплачено» есть: оно спросит дату (lib/quickClose)', () => {
        const html = renderToStaticMarkup(
            <JournalList view={journalView(EVENTS, 2026, 10, TODAY)} allowedToday={TODAY} anchorDate="2026-11-11" openDate="2026-11-10"
                busy={() => false} failed={() => false} stale={() => false} handlers={{
                    onRow: () => {}, onPaid: () => {}, onOwn: () => {}, onCycle: () => {}, onRefresh: () => {},
                }} />);
        expect(text(html)).toContain('Аванс +30 000 ₽ бронь Получено своё');
    });
});
