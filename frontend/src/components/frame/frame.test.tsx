/**
 * Каркас приложения — срез 1 вехи «Дизайн» (спека 2026-11-15-slice1-app-frame-design.md).
 * Опись: восемь прежних пунктов навигации и «+» не теряются — каждый адрес принадлежит разделу, у раздела с несколькими
 * экранами есть дорожка к каждому, «+» есть в обеих раскладках (решение 27).
 */
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import { SECTIONS, headerLine, sectionOf, showsHeader } from './sections';
import AppFrame, { FrameHeader, FrameNav, SectionTrack } from './AppFrame';
import type { PocketResponse } from '../../types/api';

const SCREENS = ['/', '/budget', '/analytics', '/months', '/funds', '/wishlist', '/strategy', '/capital', '/settings'];

describe('разделы', () => {
    it('четыре раздела в порядке капсулы', () => {
        expect(SECTIONS.map(s => s.label)).toEqual(['Сегодня', 'Журнал', 'Цели', 'Деньги']);
    });

    it('каждый прежний экран, кроме настроек, — в своём разделе', () => {
        expect(SCREENS.map(p => sectionOf(p)?.label ?? null)).toEqual(
            ['Сегодня', 'Журнал', 'Журнал', 'Журнал', 'Цели', 'Цели', 'Цели', 'Деньги', null]);
    });

    it('экраны внутри раздела — по решению 25', () => {
        expect(SECTIONS.map(s => s.screens.map(x => `${x.to} ${x.label}`))).toEqual([
            ['/ Сегодня'],
            ['/budget Журнал', '/analytics Итоги месяца', '/months По месяцам'],
            ['/funds Цели', '/wishlist Примерить покупку', '/strategy На годы вперёд'],
            ['/capital Деньги'],
        ]);
    });

    it('шапка каркаса — на всех экранах, кроме «Сегодня» и «Денег»: там её рисует экран (П6, решение 64)', () => {
        expect(SCREENS.filter(p => !showsHeader(p))).toEqual(['/', '/capital']);
        expect(showsHeader('/capital/')).toBe(false);   // косая в конце — тот же экран, шапка одна
    });
});

const pocket = (over: Partial<PocketResponse>): PocketResponse => ({
    pocket: 17000, currentBalance: 48800, buffer: 0, checkpointDate: '2026-11-12',
    horizon: { type: 'INCOME', endDate: '2026-11-25', label: 'до 25 ноября', fallback: false },
    minPoint: { date: '2026-11-24', balance: 17000, drivenBy: null },
    ...over,
} as PocketResponse);

describe('строка шапки', () => {
    it('свободно — до конца срока', () => {
        expect(headerLine(pocket({}))).toEqual({ label: 'Свободно до 25 нояб.', amount: 17000 });
    });

    it('нехватка — те же слова, что у карточки, без минуса', () => {
        expect(headerLine(pocket({ pocket: -3000, minPoint: { date: '2026-11-24', balance: -3000, drivenBy: null } })))
            .toEqual({ label: 'Не хватает до 25 нояб.', amount: 3000 });
    });

    it('ниже НЗ — сколько придётся взять', () => {
        expect(headerLine(pocket({ buffer: 20000 })))
            .toEqual({ label: 'Придётся взять из НЗ до 25 нояб.', amount: 3000 });
    });
});

const render = (path: string, el: React.ReactElement) =>
    renderToStaticMarkup(<StaticRouter location={path}>{el}</StaticRouter>);

describe('навигация', () => {
    const nav = (path: string) => render(path, <FrameNav onAdd={() => {}} />);

    it('капсула и полоса — четыре раздела и «+» в каждой', () => {
        const html = nav('/');
        for (const label of ['Сегодня', 'Журнал', 'Цели', 'Деньги']) {
            expect(html.split(`>${label}<`).length - 1, label).toBe(2);
        }
        expect(html).toContain('aria-label="Записать"');
        expect(html).toContain('>Записать<');
        expect(html).toContain('>Selfin<');
    });

    it('профиль ведёт в настройки', () => {
        const profile = nav('/').match(/<a[^>]*aria-label="Профиль и настройки"[^>]*>/)?.[0];
        expect(profile).toContain('href="/settings"');
    });

    it.each([
        ['/analytics', 'Журнал'],
        ['/strategy', 'Цели'],
        ['/capital', 'Деньги'],
    ])('на %s текущий раздел — %s', (path, label) => {
        const current = [...nav(path).matchAll(/aria-current="page"[^>]*>(?:<[^>]+>)*([^<]+)</g)].map(m => m[1]);
        expect(new Set(current)).toEqual(new Set([label]));
    });

    it('на настройках текущего раздела нет', () => {
        expect(nav('/settings')).not.toContain('aria-current');
    });
});

describe('дорожка экранов раздела', () => {
    const track = (path: string) => render(path, <SectionTrack />);

    it('у «Журнала» — Журнал, Итоги месяца и По месяцам, текущий отмечен (решение 68)', () => {
        const html = track('/analytics');
        expect(html).toContain('href="/budget"');
        expect(html).toContain('href="/months"');
        expect(html).toMatch(/href="\/analytics"[^>]*aria-current="page"|aria-current="page"[^>]*href="\/analytics"/);
    });

    it('принимает локальные инструменты журнала после вкладок', () => {
        const html = render('/budget', <SectionTrack tools={<span data-journal-tools>инструменты</span>} />);
        expect(html).toMatch(/aria-label="Экраны раздела"[\s\S]*data-journal-tools/);
        expect(html.match(/data-journal-tools/g)).toHaveLength(1);
    });

    it('не теряет инструменты и текущую вкладку на /budget/', () => {
        const html = render('/budget/', <SectionTrack tools={<span data-journal-tools>инструменты</span>} />);
        expect(html).toContain('data-journal-tools');
        expect(html).toMatch(/href="\/budget"[^>]*aria-current="page"|aria-current="page"[^>]*href="\/budget"/);
        expect(sectionOf('/budget/')?.key).toBe('journal');
    });

    it('у «Целей» — три экрана', () => {
        const html = track('/funds');
        for (const to of ['/funds', '/wishlist', '/strategy']) expect(html).toContain(`href="${to}"`);
    });

    it('у «Денег» и настроек дорожки нет', () => {
        expect(track('/capital')).not.toContain('aria-label="Экраны раздела"');
        expect(track('/settings')).not.toContain('aria-label="Экраны раздела"');
    });
});

describe('ширина «Настроек» на телефоне (ANO-231)', () => {
    it('поле названия категории не раздвигает страницу', async () => {
        const { readFileSync } = await import('node:fs');
        // С среза 3 (п. 15) поле — Field системы в листе «Новая категория»: его input сжимается сам (w-0 min-w-0).
        const src = readFileSync(new URL('../CategoriesSection.tsx', import.meta.url), 'utf8');
        const ds = readFileSync(new URL('../../ds/index.tsx', import.meta.url), 'utf8');
        expect(src).toMatch(/<Field aria-label="Название категории" placeholder="Название категории"/);
        // Имя категории в строке списка — тоже: «Техника и все для нее» раздвигало раздел до 413 на 390.
        expect(src).toMatch(/<span className="w-0 min-w-0 flex-1">\s*<span className="block truncate text-sf-body">\{c\.name\}/);
        expect(ds).toMatch(/<input ref=\{ref\} aria-invalid=\{invalid \|\| undefined\}\s*className="h-full w-0 min-w-0 flex-1/);
    });
});

describe('шапка', () => {
    const header = (p: PocketResponse | null) => render('/budget', <FrameHeader pocket={p} onReanchor={() => {}} />);

    it('«Свободно» ведёт на «Сегодня», плитка «на картах» — обновить остаток', () => {
        const html = header(pocket({}));
        expect(html).toContain('Свободно до 25 нояб.');
        expect(html).toMatch(/href="\/"[^>]*>/);
        expect(html).toContain('aria-label="На картах 48 800 ₽, обновлён 12 нояб. Обновить"');
    });

    it('на «Деньгах» — без плитки: число «Свободно» и профиль остаются', () => {
        const html = render('/capital', <FrameHeader pocket={pocket({})} onReanchor={() => {}} cards={false} />);
        expect(html).toContain('Свободно до 25 нояб.');
        expect(html).not.toContain('На картах');
        expect(html).toContain('aria-label="Профиль и настройки"');
    });

    it('без данных — без чисел, но с профилем', () => {
        const html = header(null);
        expect(html).not.toContain('₽');
        expect(html).toContain('aria-label="Профиль и настройки"');
    });

    it('мини-пейзаж — горы Ж от левого края в своём масштабе: на 1440 куски хребта, не растянутая доска 390', () => {
        const html = render('/budget', <AppFrame onAdd={() => {}} onChanged={() => {}} refreshSignal={0}>экран</AppFrame>);
        expect(html).toMatch(/<svg aria-hidden="true" viewBox="0 0 1440 104" preserveAspectRatio="xMinYMax slice"/);
    });
});

describe('после записи — свежие числа (ревью Codex на #225)', () => {
    const read = async (path: string) => (await import('node:fs')).readFileSync(new URL(path, import.meta.url), 'utf8');

    it('остатки из листа перечитывают и экран — через общий сигнал обновления', async () => {
        expect(await read('./AppFrame.tsx')).toMatch(/<UpdateBalancesSheet[\s\S]*?onSaved=\{text => \{ setBalances\(false\); setSaved\(text\); onChanged\(\); \}\}/);
        expect(await read('../../App.tsx')).toMatch(/<AppFrame .*onChanged=\{handleSuccess\}/);
    });

    it('«Обновить остатки» на «Деньгах» открывает лист каркаса, плитки там нет', async () => {
        const src = await read('./AppFrame.tsx');
        expect(src).toContain('window.addEventListener(UPDATE_BALANCES, open)');
        // Лист грузит свои числа и рисуется на любом экране, без шапки тоже: нажатие не копится и не открывает лист
        // потом на другом экране (ревью #241).
        expect(src).toContain('{balances && <UpdateBalancesSheet');
        expect(src).toContain('onReanchor={() => setBalances(true)}');
        // Шапку «Денег» рисует экран, без плитки «на картах»: она вела бы туда же (срез 4, решение 55).
        const money = await read('../../pages/Capital.tsx');
        expect(money).toContain('onUpdate={openUpdateBalances}');
        expect(money).toContain('<FrameHeader pocket={pocket} onReanchor={openUpdateBalances} cards={false} />');
    });

    it('шапка слушает удачные записи любого экрана', async () => {
        expect(await read('./AppFrame.tsx')).toMatch(/window\.addEventListener\(CHANGED, load\)/);
    });
});
