/**
 * Ожидания журнала (срез 3, пп. 10–11; доски Zh2-J8, S3-X1, S3-X4, S3-X5, S3-W1d): кружки, лист и сетка недель.
 * «Записано» — без «осталось», без цвета превышения и без полосы: граница по запрету 1.
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { FinancialEvent } from '../../types/api';
import { expectationGroups, journalView } from '../../lib/journalSections';
import { weekGrid } from '../../lib/weekGrid';
import ExpectationCircles from './ExpectationCircles';
import ExpectationSheet, { WeekBlock } from './ExpectationSheet';
import WeekGrid from './WeekGrid';
import JournalList from './JournalList';

const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: 'e', date: '2026-11-09', categoryId: 'food', categoryName: 'Продукты', type: 'EXPENSE', plannedAmount: 8000,
    factAmount: null, status: 'PLANNED', priority: 'MEDIUM', description: null, rawInput: null,
    createdAt: '2026-11-01T09:00:00', eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0,
    linkedFactsAmount: null, parentPlanDescription: null, ...over,
});

// Ноябрь 2026, сегодня — чт 12 нояб. Продукты неделей по 8 000; прошлая неделя записана сверх строки.
const TODAY = '2026-11-12';
const EVENTS = [
    ev({ id: 'w0', date: '2026-11-02', linkedFactsCount: 1, linkedFactsAmount: 8650 }),
    ev({ id: 'w1', date: '2026-11-09', linkedFactsCount: 2, linkedFactsAmount: 2440 }),
    ev({ id: 'w2', date: '2026-11-16' }),
    ev({ id: 'w3', date: '2026-11-23' }),
    ev({ id: 'w4', date: '2026-11-30' }),
    ev({ id: 'car', date: '2026-11-20', categoryId: 'car', categoryName: 'Транспорт', plannedAmount: 15000 }),
    ev({ id: 'p', eventKind: 'FACT', date: '2026-11-12', parentEventId: 'w1', plannedAmount: null, factAmount: 1240, description: 'Пятёрочка' }),
    ev({ id: 'q', eventKind: 'FACT', date: '2026-11-11', parentEventId: 'w1', plannedAmount: null, factAmount: 1200 }),
    ev({ id: 'old', eventKind: 'FACT', date: '2026-11-03', parentEventId: 'w0', plannedAmount: null, factAmount: 8650 }),
];
const groups = expectationGroups(EVENTS, 2026, 10, TODAY);
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').replace(/ /g, ' ');
/** Ни «осталось», ни цвета ошибки, ни полосы: в разметке нет слов и классов приговора. */
const VERDICT = /осталось|превыш|text-sf-error|destructive|progress|red-|width:\s*\d+%/i;

describe('кружки ожиданий — 390 (Zh2-J8)', () => {
    const html = renderToStaticMarkup(<ExpectationCircles groups={groups} onRecord={() => {}} onOpen={() => {}} />);

    it('кружок с «+» — запись; подпись — имя и сумма, она открывает лист', () => {
        expect(html).toContain('aria-label="Записать: Продукты"');
        expect(text(html)).toContain('Продукты 8 000 ₽ · неделя');
        expect(text(html)).toContain('Транспорт ≈ 15 000 ₽');
        expect(text(html)).toContain('Нажми на кружок — запись к ожиданию, на подпись — строки по датам.');
    });

    it('нет цвета превышения и полосы', () => {
        expect(html).not.toMatch(VERDICT);
    });
});

describe('лист ожидания — 390 (S3-X4, S3-X5)', () => {
    const sheet = (i: number) => renderToStaticMarkup(
        <ExpectationSheet group={groups[i]} onClose={() => {}} onEdit={() => {}} onRecord={() => {}} />);

    it('неделей: открыта эта неделя — «записано» и записи к ней; прошедшая — приглушена, с «записано»', () => {
        const html = sheet(0);
        const t = text(html);
        expect(t).toContain('ожидание · каждый понедельник по 8 000 ₽');
        expect(t).toContain('Эта неделя, 9–15 нояб. 8 000 ₽ записано 2 440 ₽');
        expect(t).toContain('Пятёрочка · сегодня 1 240 ₽');
        expect(t).toContain('Продукты · вчера 1 200 ₽');
        expect(html).toMatch(/text-sf-muted[^"]*"[^>]*><span[^>]*>2–8 нояб\., прошла<\/span><span[^>]*>8 000 · записано 8 650 ₽/);
        expect(t).toContain('Изменить ожидание');
        expect(t).toContain('Записать');
    });

    it('разовое — одной строкой с датой', () => {
        const t = text(sheet(1));
        expect(t).toContain('20 нояб., пт 15 000 ₽');
        expect(t).toContain('встают к этой строке, даже если пришлись раньше 20-го');
    });

    it('нет цвета превышения и полосы', () => {
        expect(sheet(0) + sheet(1)).not.toMatch(VERDICT);
    });
});

describe('сетка недель — 1440 (S3-W1d)', () => {
    const grid = weekGrid(groups, 2026, 10, TODAY);
    const html = renderToStaticMarkup(
        <WeekGrid grid={grid} selected={grid.selected} onSelect={() => {}} onRecord={() => {}} onEdit={() => {}} />);

    it('столбцы с понедельника, текущая — «эта»; клетки — записанное и сумма впереди', () => {
        const t = text(html);
        expect(t).toContain('2–8 эта 9–15 16–22 23–29 30–6');
        expect(t).toContain('Продукты 8 000 ₽ · неделя 8 650 2 440 8 000 8 000 8 000');
    });

    it('нажата клетка этой недели первого ожидания: под сеткой её записи, они подсвечены в списке', () => {
        expect(html).toContain('aria-pressed="true" aria-label="Продукты, 9–15 нояб."');
        expect(text(html)).toContain('Продукты · 9–15 нояб. 8 000 ₽ записано 2 440 ₽ · эти записи подсвечены в списке');
    });

    it('нет цвета превышения и полосы', () => {
        expect(html).not.toMatch(VERDICT);
    });

    it('записи нажатой клетки подсвечены в списке фоном — только на 1440', () => {
        const list = renderToStaticMarkup(
            <JournalList view={journalView(EVENTS, 2026, 10, TODAY)} allowedToday={TODAY} anchorDate={null} highlight={new Set(['p'])}
                busy={() => false} failed={() => false} stale={() => false} handlers={{
                    onRow: () => {}, onPaid: () => {}, onOwn: () => {}, onCycle: () => {}, onRefresh: () => {},
                }} />);
        const rows = list.match(/<div data-group="[^"]*"[^>]*>/g) ?? [];
        expect(rows.filter((r) => r.includes('lg:bg-sf-accent-soft'))).toHaveLength(1);
        expect(list).toMatch(/data-group="w1"[^>]*lg:bg-sf-accent-soft[^>]*>(?:(?!data-group).)*Пятёрочка/);
    });
});

describe('несколько строк в неделе — каждую можно изменить (ревью Codex на #233)', () => {
    // Неделя 16–22: две строки «Продукты» — пн 16 по 500 и ср 18 по 700.
    const two = expectationGroups([
        ev({ id: 'a', date: '2026-11-16', plannedAmount: 500 }), ev({ id: 'b', date: '2026-11-18', plannedAmount: 700 }),
    ], 2026, 10, TODAY);
    const pressed = (html: string) => (html.match(/<button[^>]*aria-pressed="true"[^>]*>[^<]*/g) ?? []).map(text);

    it('лист: строки недели выбираются, нажата первая', () => {
        const html = renderToStaticMarkup(<ExpectationSheet group={two[0]} onClose={() => {}} onEdit={() => {}} onRecord={() => {}} />);
        expect(pressed(html)).toEqual([' пн 16 · 500 ₽']);
        expect(text(html)).toContain('ср 18 · 700 ₽');
    });

    it('плашка недели показывает выбранную строку нажатой', () => {
        const html = renderToStaticMarkup(
            <WeekBlock title="t" week={two[0].weeks[0]} income={false} line={1} onLine={() => {}} />);
        expect(pressed(html)).toEqual([' ср 18 · 700 ₽']);
    });

    it('под сеткой — тот же выбор строки', () => {
        const grid = weekGrid(two, 2026, 10, TODAY);
        const html = renderToStaticMarkup(
            <WeekGrid grid={grid} selected={grid.selected} onSelect={() => {}} onRecord={() => {}} onEdit={() => {}} />);
        expect(pressed(html)).toContain(' пн 16 · 500 ₽');
        expect(text(html)).toContain('ср 18 · 700 ₽');
    });

    it('одна строка в неделе — выбора нет', () => {
        const html = renderToStaticMarkup(<ExpectationSheet group={groups[0]} onClose={() => {}} onEdit={() => {}} onRecord={() => {}} />);
        expect(html).not.toContain('aria-pressed');
    });

    it('два названия в одной категории: видны в чипах строк, подзаголовке, свёрнутой неделе и подсказке «куда пойдёт запись»', () => {
        const named = expectationGroups([
            ev({ id: 'd', date: '2026-11-16', categoryId: 'med', categoryName: 'Здоровье', plannedAmount: 15000, description: 'Стоматолог', linkedFactsCount: 1, linkedFactsAmount: 5000 }),
            ev({ id: 'a', date: '2026-11-18', categoryId: 'med', categoryName: 'Здоровье', plannedAmount: 3000, description: 'Аптека' }),
            ev({ id: 'o', date: '2026-11-25', categoryId: 'med', categoryName: 'Здоровье', plannedAmount: 4000, description: 'Окулист' }),
        ], 2026, 10, TODAY);
        const sheetHtml = renderToStaticMarkup(<ExpectationSheet group={named[0]} month="2026-11" onClose={() => {}} onEdit={() => {}} onRecord={() => {}} />);
        const t = text(sheetHtml);
        expect(t).toContain('Стоматолог, Аптека, Окулист');
        expect(t).toContain('Стоматолог · пн 16 · 15 000 ₽');
        expect(t).toContain('Аптека · ср 18 · 3 000 ₽');
        expect(t).toContain('Запись пойдёт к «Стоматолог» · пн 16 · записано 5 000 ₽');
        expect(t).toContain('Окулист');
        expect(sheetHtml).not.toMatch(VERDICT);

        const blockSecond = renderToStaticMarkup(
            <WeekBlock title="Здоровье · 16–22 нояб." week={named[0].weeks[0]} income={false} line={1} onLine={() => {}} groupTitle="Здоровье" month="2026-11" />);
        expect(text(blockSecond)).toContain('Запись пойдёт к «Аптека» · ср 18');
        expect(blockSecond).not.toMatch(VERDICT);
    });

    it('граница месяца в декабре (390 и 1440): план 30.11 с фактом 02.12 показан в листе и сетке', () => {
        const plan30 = ev({ id: 'p30', date: '2026-11-30', plannedAmount: 8000, linkedFactsCount: 1, linkedFactsAmount: 1200 });
        const dec7 = ev({ id: 'd7', date: '2026-12-07', plannedAmount: 8000 });
        const decFact = ev({ id: 'f02', eventKind: 'FACT', date: '2026-12-02', parentEventId: 'p30', plannedAmount: null, factAmount: 1200, description: 'Пятёрочка' });
        const decGroups = expectationGroups([dec7, decFact], 2026, 11, '2026-12-02', [], [plan30]);
        const sheetHtml = text(renderToStaticMarkup(<ExpectationSheet group={decGroups[0]} month="2026-12" onClose={() => {}} onEdit={() => {}} onRecord={() => {}} />));
        expect(sheetHtml).toContain('Эта неделя, 30 нояб. – 6 дек.');
        expect(sheetHtml).toContain('с 30 нояб.');
        expect(sheetHtml).toContain('Пятёрочка · сегодня 1 200 ₽');
        const decGrid = weekGrid(decGroups, 2026, 11, '2026-12-02');
        const gridHtml = text(renderToStaticMarkup(<WeekGrid grid={decGrid} selected={decGrid.selected} month="2026-12" onSelect={() => {}} onRecord={() => {}} onEdit={() => {}} />));
        expect(gridHtml).toContain('эта 30–6');
        expect(gridHtml).toContain('Продукты · 30 нояб. – 6 дек.');
        expect(gridHtml).toContain('1 200');
    });

    it('«Изменить ожидание» и «Записать» берут выбранную строку', () => {
        const src = (f: string) => readFileSync(resolve(__dirname, f), 'utf8');
        for (const f of ['./ExpectationSheet.tsx', './WeekGrid.tsx']) {
            expect(src(f)).toMatch(/onEdit\(chosen\)/);
            expect(src(f)).toMatch(/onRecord\([^)]*chosen\)/);
        }
    });
});

describe('журнал: старые карточки ожиданий ушли, их место заняли кружки и сетка', () => {
    const page = readFileSync(resolve(__dirname, '../../pages/Budget.tsx'), 'utf8');

    it('«Записать» идёт через recordTo: явная строка или копилка/архив — PlanFactSheet с UndoToast, кружок — форма «+» со сменой ключа', () => {
        expect(page).toMatch(/const record = \(g: ExpectationGroup, line\?: FinancialEvent\) => \{\s*const to = recordTo\(g, line, viaForm \?\? undefined\);/);
        // Форма «+» пишет ожиданием только живые категории не «брони» (ревью Codex на #233, круги 3 и 4).
        expect(page).toMatch(/fetchCategories\(\)\.then\(c => \{[^}]*setViaForm\(new Set\(c\.filter\(x => x\.priority !== 'HIGH'\)\.map\(x => x\.id\)\)\)/);
        expect(page).toMatch(/'planId' in to \? openFactSheet\(\{ planId: to\.planId, fromExpectation: true \}\) : openAdding\(to\.preset\)/);
        expect(page).not.toMatch(/setAdding\(g\.preset\)|setAdding\(sheetGroup\.preset\)/);
        // Лист и сетка отдают выбранную строку.
        expect(page).toMatch(/onRecord=\{line => \{ setSheetKey\(null\); record\(sheetGroup, line\); \}\}/);
        expect(page).toMatch(/<WeekGrid[^/]*onRecord=\{record\}/);
    });

    it('повторный ввод из ожиданий во время UndoToast (дефект 3): формы и всплывашка с монотонным key и безопасным закрытием', () => {
        expect(page).toContain('<QuickAddModal key={adding.id} preset={adding.preset}');
        expect(page).toContain('onClose={() => setAdding(cur => (cur?.id === adding.id ? null : cur))}');
        expect(page).toContain('<UndoToast key={written.id} text={written.text}');
        expect(page).toContain('onDone={() => setWritten(cur => (cur?.id === written.id ? null : cur))}');
        expect(page).toContain('<PlanFactSheet key={factSheet.id} plan={plan}');
        expect(page).toContain('if (w && factSheet.fromExpectation) showWritten(w);');
    });

    it('страница рисует кружки, лист и сетку, а не ExpectationCards', () => {
        expect(page).not.toMatch(/ExpectationCards|expectationCards|expectationsSummary/);
        expect(page).toMatch(/<ExpectationCircles/);
        expect(page).toMatch(/<ExpectationSheet/);
        expect(page).toMatch(/<WeekGrid/);
    });

    it('записи шести дней после месяца и планы шести дней до месяца дочитываются и идут в ожидания', () => {
        expect(page).toMatch(/const tail = afterMonth\(year, month\);[\s\S]*const prev = beforeMonth\(year, month\);[\s\S]*fetchEvents\(tail\.start, tail\.end\)[\s\S]*fetchEvents\(prev\.start, prev\.end\)/);
        expect(page).toMatch(/expectationGroups\(events, year, month, today, after, before\)/);
    });
});
