import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';

/**
 * ANO-123, правило 12: цвет — не приговор. Разница план-факт и дрейф сверки показываются
 * нейтрально: красный «против» и зелёный «в пользу» — оценка, а дрейф — мера учёта, и красный
 * на нём говорит «ты не записал» (правило 5).
 *
 * Сторож по исходнику: компонентных тестов нет, а вернуть цвет — правка в одну строку.
 * Спека: docs/superpowers/specs/2026-09-26-no-verdict-colors-design.md.
 */
const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const VERDICT = /color-(danger|success)/;

/** Кусок исходника от первого маркера до второго — чтобы не задеть законный красный ошибки. */
function span(src: string, from: string, to: string): string {
    const i = src.indexOf(from);
    expect(i, `маркер «${from}» пропал — сторож надо переписать, а не отключить`).toBeGreaterThanOrEqual(0);
    const j = src.indexOf(to, i);
    return src.slice(i, j > i ? j : undefined);
}

describe('цвет — не приговор (ANO-123)', () => {
    it('«Итоги месяца»: разница — знаком, без цвета и без «в пользу»; метки вида и полос — что это, а не хорошо ли (ANO-172)', () => {
        // С среза 5 таблица план-факт — строки и полосы (решение 66): разница — diffWord, тот же знак lib/planFact.
        const src = read('../pages/Analytics.tsx') + read('../components/analytics/CategorySheet.tsx');
        expect(src).not.toMatch(VERDICT);
        expect(src).not.toMatch(/deltaColor|favourable|destructive|sf-error|#ef4444|#22c55e|green-|red-/);
        expect(src).toMatch(/diffWord\(/);
        expect(read('./monthTotals.ts')).toMatch(/differenceSign\(d\)/);
    });

    it('прирост капитала — без зелёного и красного, направление показывает знак (Р7; срез 4, «Деньги»)', () => {
        for (const file of ['../components/money/MoneyView.tsx', '../components/money/MoneyChart.tsx']) {
            const src = read(file);
            expect(src).not.toMatch(VERDICT);
            expect(src).not.toMatch(/sf-error/);
            expect(src).toMatch(/fmtSigned\(/);
        }
    });

    it('таблица за месяцы: «Доходы минус расходы» — без красного фона и без красного и зелёного (Р4)', () => {
        // Карта C1, Р4: спека 26.09 сняла оценку с разницы, а эту строку не упомянула. Зелёный
        // плюс без красного минуса остался бы той же оценкой, только незаметнее.
        // С среза 5 таблица — на «По месяцам» (решение 68).
        const row = span(read('../pages/Months.tsx'), 'function MonthsRow', '/** Таблица под столбцами');
        expect(row).not.toMatch(/destructive|sf-error/);
        expect(row).not.toMatch(VERDICT);
        expect(span(row, 'const actualColor', ';')).not.toMatch(/BALANCE|total/);
    });

    it('журнал: «факт» под строкой плана — без цвета «в пользу» и «против»', () => {
        // Пункт 6 от 07.09. Перемер 26.09 сначала записал его ушедшим — grep был обрезан
        // head -10, и строка журнала в выдачу не попала; поймала проверка типов.
        // С среза 3 «факт X» под планом — «оплачено X» в подписи строки, цветом подписи (доска S3-F7).
        const src = read('../pages/Budget.tsx') + read('../components/journal/JournalList.tsx');
        expect(src).not.toMatch(/deltaColor|favourable/);
        expect(span(src, '{r.sub &&', '</div>')).not.toMatch(/VERDICT|color-|text-sf-(error|accent)|style=/);
        expect(src).not.toMatch(VERDICT);
    });

    it('дрейф в «Настройках» — нейтральным цветом', () => {
        const src = read('../pages/Settings.tsx');
        expect(span(src, 'Дрейф интервала', 'дрейф {')).not.toMatch(VERDICT);
        // С П7 «Настройки» на деталях ds/: приговор там — классом.
        expect(span(src, 'Дрейф интервала', 'дрейф {')).not.toMatch(/text-sf-(error|accent)|style=/);
    });

    it('разница в листе «Обновить остатки» — нейтральным цветом', () => {
        const src = read('../components/money/UpdateBalancesSheet.tsx');
        expect(span(src, '{note &&', '</div>')).not.toMatch(/VERDICT|text-sf-(error|accent)|style=/);
        expect(src).not.toMatch(VERDICT);
    });
});
