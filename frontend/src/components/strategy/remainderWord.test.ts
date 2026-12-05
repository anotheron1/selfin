import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';

/**
 * Сторож по исходнику (Р1, ANO-23): остаток по месяцам в «Что с капиталом» называется одним словом — «остаток»
 * (правило 13, решение 24.09). На «На годы вперёд» с среза 6 тот же остаток — «на картах на конец месяца» (S6-YA,
 * S6-YM): слово доски, а не «баланс».
 *
 * Спека: docs/superpowers/specs/2026-10-04-strategy-from-core-design.md
 */
const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

describe('остаток по месяцам называется «остаток» (Р1)', () => {
    it('«На годы вперёд»: график и лист месяца — «на картах на конец», не «баланс»', () => {
        const src = read('../../pages/Strategy.tsx') + read('./MonthSheet.tsx');
        expect(src).toContain('На картах на конец месяца');
        expect(src).toContain('>На картах на конец<');
        expect(src).not.toMatch(/Баланс/);
    });

    it('подсказка графика «Что с капиталом»', () => {
        const src = read('../wishlist/WishlistImpactChart.tsx');
        expect(src).toContain('Остаток: {fmtRub(row.account)}');
        expect(src).not.toContain('Счёт:');
    });
});
