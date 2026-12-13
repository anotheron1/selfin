import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { composeTimeline, dismissedNotice, dismissQuestion, withoutMade } from './wishlistUtils';
import type { MonthDelta, WishlistItem } from '../../types/api';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const PAGE = '../../pages/Wishlist.tsx';

const baseline = [
    { account: 100000, capital: 500000 },
    { account: 90000, capital: 500000 },
    { account: 80000, capital: 500000 },
]; // index 0 = current+1

describe('composeTimeline', () => {
    it('returns baseline when no active items', () => {
        const out = composeTimeline(baseline, []);
        expect(out).toEqual(baseline);
    });

    it('applies a single delta cumulatively from its month', () => {
        const delta: MonthDelta[] = [{ monthIndex: 1, accountDelta: -50000, capitalDelta: -50000 }];
        const out = composeTimeline(baseline, [{ active: true, delta }]);
        expect(out[0].account).toBe(100000);          // before
        expect(out[1].account).toBe(40000);           // 90000 - 50000
        expect(out[2].account).toBe(30000);           // 80000 - 50000 (cumulative)
    });

    it('excludes disabled items', () => {
        const delta: MonthDelta[] = [{ monthIndex: 0, accountDelta: -50000, capitalDelta: 0 }];
        const out = composeTimeline(baseline, [{ active: false, delta }]);
        expect(out).toEqual(baseline);
    });

    it('sums multiple items in the same month', () => {
        const a: MonthDelta[] = [{ monthIndex: 0, accountDelta: -10000, capitalDelta: 0 }];
        const b: MonthDelta[] = [{ monthIndex: 0, accountDelta: -20000, capitalDelta: 0 }];
        const out = composeTimeline(baseline, [{ active: true, delta: a }, { active: true, delta: b }]);
        expect(out[0].account).toBe(70000);   // 100000 - 30000
    });
});

describe('путь назад у отложенной (ANO-107)', () => {
    // «Отложить» было дорогой в один конец: строка пропадала отовсюду. С среза 6 отложенные — «Отложено — N» раскрытием
    // на «Примерить покупку» (П11, П24), а заметка после «Отложить» говорит, где их искать.

    it('заметка после «Отложить» говорит, где вернуть', () => {
        expect(dismissedNotice('Велосипед')).toBe('Отложено: «Велосипед». Вернуть можно ниже — в «Отложено».');
    });

    it('«Отложить» ставит эту заметку — и сразу, и после вопроса о созданном', () => {
        const page = read(PAGE);
        expect(page).toMatch(/afterWrite\(refOf\(w\)\);\s*if \(to === 'DISMISSED'\) setNotice\(dismissedNotice\(w\.name\)\);/);
        expect(page).toMatch(/afterWrite\(refOf\(item\)\);\s*if \(to === 'DISMISSED'\) setNotice\(dismissedNotice\(item\.name\)\);/);
    });

    it('«Отложено — N» раскрытием: у отложенной — «Вернуть в обсуждение» и «Удалить», ни кружка, ни «Решить»', () => {
        const page = read(PAGE);
        expect(page).toMatch(/Отложено — \{dismissed\.length\}/);
        const block = page.slice(page.indexOf('{showDismissed && dismissed.map'), page.indexOf('Новая хотелка'));
        expect(block).toMatch(/openRemove\(w\)/);
        expect(block).toMatch(/status\(w, 'OPEN'\)[\s\S]{0,120}Вернуть в обсуждение/);
        expect(block).not.toMatch(/<Circle|onOpen=/);
    });
});

// ANO-210: «Отложить» у хотелки, из которой создан план или копилка, молча оставлял созданное в
// расчёте. Замер 28.09: план на 10.10 на 1 111 ₽ остался в журнале, свободно −198 323. Спека модуля
// 29.05 — «FIXED → DISMISSED с подтверждением, артефакт остаётся или удаляется по явному выбору».
describe('«Отложить» у хотелки с созданным спрашивает (ANO-210)', () => {
    const item = (status: WishlistItem['status'], convertedTo: WishlistItem['convertedTo']) => ({ status, convertedTo });

    it('зафиксированная в план — строка про план и галочка «Удалить и созданный план»', () => {
        expect(dismissQuestion(item('FIXED', { kind: 'EVENT', id: 'p' }))).toEqual({
            stays: 'Созданный план останется в расчёте.', also: 'Удалить и созданный план',
        });
    });

    it('зафиксированная в копилку — про копилку', () => {
        expect(dismissQuestion(item('FIXED', { kind: 'FUND', id: 'f' }))).toEqual({
            stays: 'Созданная копилка останется в расчёте.', also: 'Удалить и созданную копилку',
        });
    });

    it('решённая «Частями» — про покупку частями и платежи, не про копилку (стенд, Т21; П1 спринта 9 — одно имя с отказом)', () => {
        // Решение 72: «В кредит» → «Частями». Отказ под вопросом (`dismissFailure`) — «покупка частями»: в одном окне одно имя.
        expect(dismissQuestion(item('FIXED', { kind: 'FUND', id: 'f' }), 'CREDIT')).toEqual({
            stays: 'Созданная покупка частями и её платежи останутся в расчёте.', also: 'Удалить и созданную покупку частями',
        });
        expect(Object.values(dismissQuestion(item('FIXED', { kind: 'FUND', id: 'f' }), 'CREDIT')!).join(' ')).not.toMatch(/кредит/);
        expect(dismissQuestion(item('FIXED', { kind: 'FUND', id: 'f' }), 'SAVINGS')?.also).toBe('Удалить и созданную копилку');
    });

    it('без созданного вопроса нет — ни у зафиксированной без конверсии, ни у обсуждаемой', () => {
        expect(dismissQuestion(item('FIXED', null))).toBeNull();
        expect(dismissQuestion(item('OPEN', null))).toBeNull();
    });

    it('вернувшаяся в обсуждение с созданным — тот же вопрос: план остался бы в расчёте молча', () => {
        expect(dismissQuestion(item('OPEN', { kind: 'EVENT', id: 'p' }))).not.toBeNull();
    });
});

/**
 * ANO-237, ANO-226: «Вернуть в обсуждение» у решённой — в любой момент; с созданным планом или копилкой — тот же вопрос,
 * что у «Отложить», без — сразу. С среза 6 — у строки «Решено» (П10, П22).
 */
describe('«Вернуть в обсуждение» у решённой (ANO-237)', () => {
    it('у строки «Решено» — «Вернуть в обсуждение»', () => {
        const page = read(PAGE);
        const block = page.slice(page.indexOf('{fixed.map'), page.indexOf('{dismissed.length > 0'));
        expect(block).toMatch(/status\(w, 'OPEN'\)[\s\S]{0,120}Вернуть в обсуждение/);
    });

    it('с созданным — вопрос, без — сразу: обработчик спрашивает и для возврата, и для «Отложить»', () => {
        expect(read(PAGE)).toMatch(/if \(dismissQuestion\(w\)\) \{ setDismissError\(null\); setDismiss\(\{ item: w, to \}\); return; \}/);
    });
});

describe('withoutMade — цель или кредит, созданные из хотелки, не второй строкой (стенд: «Решено» с дублями)', () => {
    const w = (id: string, to: string | null) => ({ id, convertedTo: to ? { kind: 'FUND' as const, id: to } : null });

    it('строку, на которую указывает convertedTo другой, убирает; остальные — как были', () => {
        const list = [w('wish', 'fund'), w('fund', null), w('other', null), w('event-made', null)];
        expect(withoutMade(list).map(x => x.id)).toEqual(['wish', 'other', 'event-made']);
    });

    it('без созданного — список тот же', () => {
        const list = [w('a', null), w('b', null)];
        expect(withoutMade(list)).toEqual(list);
    });
});

describe('страница строит списки без созданного (сторож по исходнику)', () => {
    it('«Хотелки», «Решено», «Отложено» — из withoutMade', () => {
        const page = read(PAGE);
        expect(page).toMatch(/const rows = withoutMade\(wishes \?\? \[\]\);/);
        for (const s of ['OPEN', 'FIXED', 'DISMISSED']) expect(page).toContain(`rows.filter(w => w.status === '${s}')`);
    });
});

describe('«Решено»: «Отложить» и «Удалить» прямо у строки, как у старой карточки (опись П11, П23)', () => {
    it('у решённой — «Вернуть в обсуждение», «Отложить» и «Удалить» с теми же вопросами', () => {
        const page = read(PAGE);
        const block = page.slice(page.indexOf('{fixed.map(w => {'), page.indexOf('{dismissed.length > 0 && ('));
        expect(block).toContain("status(w, 'OPEN')");
        expect(block).toContain("status(w, 'DISMISSED')");
        expect(block).toContain('openRemove(w)');
    });
});
