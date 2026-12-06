import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import {
    refKey, sameRef, realizationScope, defaultTryOn, tryOnDate,
} from './sandboxMath';
import type { SandboxItem } from '../types/api';

describe('sandboxMath: refs', () => {
    it('refKey и sameRef', () => {
        expect(refKey({ type: 'FUND', id: 'x' })).toBe('FUND:x');
        expect(sameRef({ type: 'EVENT', id: 'a' }, { type: 'EVENT', id: 'a' })).toBe(true);
        expect(sameRef({ type: 'EVENT', id: 'a' }, { type: 'FUND', id: 'a' })).toBe(false);
        expect(sameRef(null, null)).toBe(true);
        expect(sameRef(null, { type: 'FUND', id: 'a' })).toBe(false);
    });
});

describe('sandboxMath: realizationScope (§7 «до реализации появляется/исчезает»)', () => {
    it('нет включённых датированных → null', () => {
        expect(realizationScope([])).toBeNull();
        expect(realizationScope([null, undefined])).toBeNull();
    });

    it('две датированные → DATE:максимальная', () => {
        expect(realizationScope(['2026-12-14', '2026-09-30'])).toBe('DATE:2026-12-14');
        expect(realizationScope([null, '2026-08-20'])).toBe('DATE:2026-08-20');
    });
});

// lastDayOfMonth / stretchTargetDate уехали на сервер вместе с ANO-34 §1
// (SandboxLayoutStretchTargetDateTest хранит ровно эти случаи).

describe('sandboxMath: defaultTryOn', () => {
    it('копилка → дефолты из серверных полей', () => {
        const item: SandboxItem = {
            ref: { type: 'FUND', id: 'f' }, kind: 'SAVINGS', name: 'Горнолыжка',
            amount: 60000, date: '2026-12-14', stretchMonthsMax: 5, stretchMonthsDefault: 5,
            creditRate: null, creditTermMonths: null, wishlistStatus: 'FIXED', inBaseline: true,
        };
        const t = defaultTryOn(item);
        expect(t.ref).toEqual({ type: 'FUND', id: 'f' });
        expect(t.amount).toBe(60000);
        expect(t.date).toBe('2026-12-14');
        expect(t.stretchMonths).toBe(5);
    });

    it('хотелка без даты → date пустая, stretch 0', () => {
        const item: SandboxItem = {
            ref: { type: 'EVENT', id: 'e' }, kind: 'WISHLIST', name: 'Рюкзак',
            amount: 8500, date: null, stretchMonthsMax: null, stretchMonthsDefault: 0,
            creditRate: null, creditTermMonths: null, wishlistStatus: 'OPEN', inBaseline: false,
        };
        const t = defaultTryOn(item);
        expect(t.date).toBe('');
        expect(t.stretchMonths).toBe(0);
    });
});

/**
 * ANO-236. Хотелка с прошедшей датой не примерялась: строка слала дату как есть, сервер отвечал 400 «tryOn.date
 * обязательна и строго в будущем», и примерка сбрасывалась. Теперь — на 1-е число следующего месяца, с пометкой,
 * как карточка «Что с капиталом» подставляет срок хотелке без срока (ANO-29). Правило 5: ответ на устаревших данных.
 */
describe('примерка с прошедшей датой (ANO-236)', () => {
    const today = '2026-10-27';

    it('прошедшая дата и сегодняшняя — на 1-е число следующего месяца: сервер ждёт строго будущую', () => {
        expect(tryOnDate('2026-09-01', today)).toBe('2026-11-01');
        expect(tryOnDate('2026-10-27', today)).toBe('2026-11-01');
        expect(tryOnDate('2026-11-15', '2026-12-10')).toBe('2027-01-01');
    });

    it('будущая дата — как есть', () => {
        expect(tryOnDate('2026-10-28', today)).toBe('2026-10-28');
        expect(tryOnDate('2027-09-06', today)).toBe('2027-09-06');
    });

    it('страница шлёт подставленную дату только у хотелок; «Решить» не записывает подставленную молча (сторож)', () => {
        const page = readFileSync(new URL('../pages/Wishlist.tsx', import.meta.url), 'utf8');
        expect(page).toMatch(/draft\.enabled\.filter\(t => t\.date\)\.map\(t => \(\{ \.\.\.t, date: tryOnDate\(t\.date, today\) \}\)\)/);
        expect(page).toMatch(/const today = serverTodayIso\(new Date\(\)\);/);
        expect(page).toMatch(/today=\{today\}/);
        // «Решить» не берёт прошедшую дату: «Когда» пусто, «В план» ждёт новую — план получает то, что выбрали (ANO-236).
        const decide = readFileSync(new URL('../components/tryon/DecideSheet.tsx', import.meta.url), 'utf8');
        expect(decide).toMatch(/return d && d > today \? d : '';/);
    });

    it('срок «до реализации» — из тех же подставленных дат, что уходят в запрос (ревью Codex на #211)', () => {
        // По исходным датам срок с прошедшей хотелкой уходил в прошлое, а с ещё одной на 15.11 кончался раньше
        // 1 декабря — и подставленный отток в расчёт не попадал.
        const page = readFileSync(new URL('../pages/Wishlist.tsx', import.meta.url), 'utf8');
        expect(page).toMatch(/\.\.\.draft\.enabled\.map\(t => \(t\.date \? tryOnDate\(t\.date, today\) : t\.date\)\)/);
        expect(realizationScope(['2026-09-01', '2026-11-15'].map(d => tryOnDate(d, '2026-11-08')))).toBe('DATE:2026-12-01');
    });
});
