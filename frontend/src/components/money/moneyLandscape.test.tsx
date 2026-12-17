/**
 * Шапка «Денег» с горами (П6 спринта 9, решение 64). Разметка — на сервере, как money.test.tsx; нажатия — стенд.
 * Опись шапки до правки — 11 функций (заметка `s9-p6-state.md`): что каркас делал на «Деньгах», делает экран.
 */
import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { StaticRouter } from 'react-router-dom/server';
import { isValidElement, type ReactElement, type ReactNode } from 'react';
import { Group, MoneyScene, type Open } from './MoneyLandscape';
import Capital, { MoneyPage } from '../../pages/Capital';
import { buildMoneyLandscape, type MoneyData } from '../../lib/moneyLandscape';
import type { Account, CapitalItem, PocketResponse } from '../../types/api';

const car = { id: 'car', kind: 'ASSET', name: 'Машина', currentValue: 850_000, isArchived: false } as CapitalItem;
const flat = { id: 'flat', kind: 'ASSET', name: 'Квартира', currentValue: 6_500_000, isArchived: false } as CapitalItem;
const loan = { id: 'loan', kind: 'LIABILITY', name: 'Кредит на машину', currentValue: 320_000, isArchived: false } as CapitalItem;
const card = { id: 'cr', name: 'Кредитка', kind: 'CREDIT' } as Account;
const DATA: MoneyData = {
    main: 48_800, savings: [{ name: 'Отпуск', sum: 30_000 }, { name: 'НЗ', sum: 60_000 }],
    things: [{ item: car, kind: 'car' }, { item: flat, kind: 'house' }],
    debts: [{ name: 'Кредитка', sum: 15_000, account: card }, { name: 'Кредит на машину', sum: 320_000, item: loan }], debtTotal: 335_000,
};
const noop = () => {};
const scene = (open: Open, size: 'narrow' | 'wide' = 'narrow', data = DATA) => renderToStaticMarkup(
    <MoneyScene m={buildMoneyLandscape(data, size)} id="t" open={open} onOpen={noop} onAccount={noop} onItem={noop} />,
).replace(/[  ]/g, ' ');

describe('горы «Денег»', () => {
    const html = scene(null);

    it('слои от дальнего: хребет долгов, солнце, накопительные, основная, холм с лесом, луг, дорога, вещи', () => {
        const order = ['data-layer="debts"', 'url(#t-glow)', 'fill="var(--sf-land-far)"', 'fill="var(--sf-land-mid)"', 'fill="var(--sf-land-near)"',
            'data-layer="meadow"', 'data-layer="road"', 'data-thing="house"', 'data-thing="car"'].map(s => html.indexOf(s));
        expect(order.every(p => p >= 0)).toBe(true);
        expect([...order].sort((a, b) => a - b)).toEqual(order);
    });
    it('цвета — переменными темы: днём и ночью из ds/tokens.css', () => {
        expect(html).not.toMatch(/fill="#[0-9A-Fa-f]{3,6}"/);
        expect(html).toContain('fill="var(--sf-land-far)"');
        expect(html).toContain('fill="var(--sf-land-window)"');
    });
    it('подпись у каждой вершины, у посёлка и у долгов — пунктиром, без флажков и обводок', () => {
        for (const t of ['>Основная<', '>48 800<', '>НЗ<', '>60 000<', '>Отпуск<', '>Имущество<', '>7,3 млн<', '>Долги<', '>335 000<']) {
            expect(html).toContain(t);
        }
        expect(html.match(/stroke-dasharray="2 3"/g)).toHaveLength(5);
    });
    it('описание для чтения с экрана', () => expect(html).toContain('aria-label="Горы денег: основная 48 800 ₽;'));
    it('посёлок и долги — кнопки «из чего», свёрнуты', () => {
        expect(html).toContain('aria-label="Имущество 7,3 млн — из чего"');
        expect(html).toContain('aria-label="Долги 335 000 — из чего"');
        expect(html.match(/aria-expanded="false"/g)).toHaveLength(2);
    });
    it('нажатие на посёлок — строки «имя сумма» вместо одной суммы; строка открывает лист вещи (S4-R10)', () => {
        const v = scene('village');
        expect(v).toContain('aria-expanded="true"');
        expect(v).not.toContain('>Имущество<');
        expect(v).toContain('aria-label="Квартира 6,5 млн — открыть"');
        expect(v).toContain('aria-label="Машина 850 000 — открыть"');
        // Нажимается вся строка, а не буквы: у каждой — прозрачная полоса в шаг строк.
        expect(v.match(/height="15" fill="transparent"/g)).toHaveLength(2);
        expect(v).toContain('>Долги<');   // долги не раскрыты
    });
    it('пока раскрыто, остальные подписи гаснут — строки шире одной суммы; свёрнуто — все в полную силу', () => {
        expect(html).not.toContain('opacity="0.2"');
        const v = scene('village');
        expect(v).toMatch(/<g opacity="0.2"><g><path[^>]*><\/path><text[^>]*>Основная</);
        expect(v).toMatch(/<g opacity="0.2"><g><path[^>]*><\/path><text[^>]*>Долги</);
    });
    it('долг без строк «из чего» — просто подпись, не кнопка', () => {
        const d = scene(null, 'narrow', { ...DATA, debts: [] });
        expect(d).toContain('>Долги<');
        expect(d).not.toContain('aria-label="Долги 335 000 — из чего"');
    });
    it('нажатие на долги — из чего они: кредитка и долг', () => {
        const d = scene('debts');
        expect(d).toContain('aria-label="Кредит на машину 320 000 — открыть"');
        expect(d).toContain('aria-label="Кредитка 15 000 — открыть"');
        expect(d).toContain('>Имущество<');
    });
    it('1440 — та же сцена по всей ширине', () => {
        const w = scene(null, 'wide');
        expect(w).toContain('viewBox="0 0 1440 314"');
        expect(w).toContain('>НЗ<');
    });
    it('нет вещей и долгов — нет посёлка, дороги, хребта и их подписей', () => {
        const e = scene(null, 'narrow', { ...DATA, things: [], debts: [], debtTotal: 0 });
        for (const t of ['data-layer="road"', 'data-layer="debts"', 'data-thing', '>Имущество<', '>Долги<', 'role="button"']) {
            expect(e).not.toContain(t);
        }
    });
});

const pocket = { pocket: 17_000, currentBalance: 48_800, buffer: 0, checkpointDate: '2026-11-12',
    horizon: { type: 'INCOME', endDate: '2026-11-25', label: '', fallback: false },
    minPoint: { date: '2026-11-20', balance: 17_000, drivenBy: null }, trajectory: [], upcoming: [], breakdown: [] } as unknown as PocketResponse;
const page = (mountains: MoneyData | null) => renderToStaticMarkup(
    <StaticRouter location="/capital">
        <MoneyPage pocket={pocket} mountains={mountains} onAccount={noop} onItem={noop}><p>список</p></MoneyPage>
    </StaticRouter>,
).replace(/[  ]/g, ' ');

/** Нажатия статический рендер не видит: группа — как функция, обработчики — свойства её элементов (как hintBubble.test). */
type El = ReactElement<{ role?: string; 'aria-label'?: string; onClick?: (e: unknown) => void; children?: ReactNode }>;
const walk = (n: ReactNode, out: El[] = []): El[] => {
    if (Array.isArray(n)) n.forEach(c => walk(c, out));
    else if (isValidElement(n)) { out.push(n as El); walk((n as El).props.children, out); }
    return out;
};
const press = (el: El) => { let stopped = false; el.props.onClick!({ stopPropagation: () => { stopped = true; } }); return stopped; };

describe('нажатия в горах', () => {
    const m = buildMoneyLandscape(DATA, 'narrow');
    const calls: string[] = [];
    const group = (name: 'village' | 'debts', open: Open) => walk(Group({
        g: m[name]!, name, open, onOpen: o => calls.push(`open:${o}`),
        onAccount: a => calls.push(`account:${a.id}`), onItem: i => calls.push(`item:${i.id}`),
    }));
    const button = (els: El[], label: string) => els.find(e => e.props.role === 'button' && e.props['aria-label']?.startsWith(label))!;

    it('нажатие на свёрнутое раскрывает, на раскрытое — сворачивает; до неба не доходит', () => {
        calls.length = 0;
        expect(press(button(group('village', null), 'Имущество'))).toBe(true);
        expect(press(button(group('debts', 'village'), 'Долги'))).toBe(true);
        expect(press(button(group('debts', 'debts'), 'Долги'))).toBe(true);
        expect(calls).toEqual(['open:village', 'open:debts', 'open:null']);
    });
    it('строка открывает своё: кредитка — лист карты, долг и вещь — лист вещи', () => {
        calls.length = 0;
        const debts = group('debts', 'debts');
        expect(press(button(debts, 'Кредитка'))).toBe(true);
        press(button(debts, 'Кредит на машину'));
        press(button(group('village', 'village'), 'Квартира'));
        expect(calls).toEqual(['account:cr', 'item:loan', 'item:flat']);
    });
    it('нажатие мимо — по небу — сворачивает', () => {
        calls.length = 0;
        const svg = MoneyScene({ m, id: 't', open: 'village', onOpen: o => calls.push(`open:${o}`), onAccount: noop, onItem: noop }) as El;
        svg.props.onClick!({});
        expect(calls).toEqual(['open:null']);
    });
});

describe('опись шапки «Денег» (было в каркасе — теперь на экране)', () => {
    const html = page(DATA);
    it('1. небо градиентом', () => expect(html).toContain('var(--sf-sky-top)_0%,var(--sf-sky-mid)_52%,var(--sf-sky-bottom)_100%'));
    it('2. вместо мини-пейзажа — горы «Денег», на 390 и на 1440', () => {
        expect(html).toContain('viewBox="0 0 390 360"');
        expect(html).toContain('viewBox="0 0 1440 314"');
    });
    it('3–4. «Свободно до …» и число — ссылкой на «Сегодня»', () => {
        expect(html).toMatch(/<a [^>]*href="\/"[^>]*>.*Свободно до 25 нояб\./);
        expect(html).toContain('17 000');
    });
    it('6. плитки «на картах» нет (решение 55)', () => expect(html).not.toContain('На картах'));
    it('7. профиль → настройки', () => expect(html).toContain('href="/settings"'));
    it('9. список заходит на небо скруглением', () => {
        expect(html).toMatch(/-mt-3\.5 rounded-t-sf-page bg-sf-page"><div class="mx-auto w-full max-w-\[1180px\]"><p>список<\/p>/);
    });
    it('10. ширина содержимого на 1440 — 1180 по центру, и у шапки, и у списка', () => {
        expect(html.match(/max-w-\[1180px\]/g)).toHaveLength(2);
    });
    it('экран при загрузке — в той же шапке: небо и профиль, «Загрузка…» под ними', () => {
        const html = renderToStaticMarkup(<StaticRouter location="/capital"><Capital /></StaticRouter>);
        expect(html).toContain('var(--sf-sky-top)_0%');
        expect(html).toContain('href="/settings"');
        expect(html).toMatch(/rounded-t-sf-page[^>]*>.*Загрузка…/);
    });
    it('5. число шапки перечитывается с экраном: после записи и по сигналу, старый ответ не затирает новый', async () => {
        const src = (await import('node:fs')).readFileSync(new URL('../../pages/Capital.tsx', import.meta.url), 'utf8');
        expect(src).toContain('fetchPocket().then(p => { if (n === seq.current) setPocket(p); })');
        expect(src).toContain('window.addEventListener(CHANGED, reload)');
        expect(src).toContain('[reload, refreshSignal]');
    });
    it('пока данных нет — небо, «Свободно до …» и профиль без гор', () => {
        const empty = page(null);
        expect(empty).toContain('Свободно до 25 нояб.');
        expect(empty).toContain('href="/settings"');
        expect(empty).not.toContain('<svg viewBox');
    });
});
