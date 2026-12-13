import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { askDateChoices, askDateNote, closePlanOf, expectationOwnEffect, ownEffect, planRest, restQuestion } from './ownFact';
import type { FinancialEvent } from '../types/api';

const plan = (over: Partial<FinancialEvent> = {}) => ({
    id: 'p', eventKind: 'PLAN', type: 'EXPENSE', priority: 'HIGH', plannedAmount: 25000, linkedFactsAmount: 0,
    linkedFactsCount: 0, date: '2026-11-12', status: 'PLANNED', ...over,
}) as FinancialEvent;

/** Срез 3 п. 3 (S3-F6, S3-F9, S3-F9b, решение 52): «своё» у брони. */
describe('planRest', () => {
    it('остаток — план минус записанное к нему', () => {
        expect(planRest(plan({ linkedFactsAmount: 10000 }))).toBe(15000);
        expect(planRest(plan({ linkedFactsAmount: 30000 }))).toBe(0);
    });
});

describe('restQuestion', () => {
    it('у брони записано меньше остатка — вопрос, по умолчанию «Доплачу позже»', () => {
        expect(restQuestion(plan(), 10000)).toEqual({ rest: 15000, options: ['Доплачу позже', 'Больше не нужно'] });
    });
    it('у доходной брони — свои слова', () => {
        expect(restQuestion(plan({ type: 'INCOME' }), 10000)?.options).toEqual(['Придут позже', 'Больше не жду']);
    });
    it('весь остаток или больше — вопроса нет', () => {
        expect(restQuestion(plan(), 25000)).toBeNull();
        expect(restQuestion(plan(), 30000)).toBeNull();
    });
    it('не бронь — вопроса нет: ожидание и так не держится после своей даты', () => {
        expect(restQuestion(plan({ priority: 'MEDIUM' }), 1000)).toBeNull();
        expect(restQuestion(plan({ priority: 'LOW' }), 1000)).toBeNull();
    });
    it('суммы нет — вопроса нет', () => {
        expect(restQuestion(plan(), null)).toBeNull();
    });
});

describe('closePlanOf', () => {
    it('«Больше не нужно» — closePlan в запросе; «Доплачу позже» — нет', () => {
        expect(closePlanOf(plan(), 10000, 'close')).toBe(true);
        expect(closePlanOf(plan(), 10000, 'later')).toBeUndefined();
    });
    it('вопроса не было — признака нет, даже если выбор остался от прежней суммы', () => {
        expect(closePlanOf(plan(), 25000, 'close')).toBeUndefined();
        expect(closePlanOf(plan({ priority: 'MEDIUM' }), 100, 'close')).toBeUndefined();
    });
});

describe('ownEffect', () => {
    it('«Доплачу позже» — остаток держится бронью', () => {
        expect(ownEffect(plan(), 10000, 'later')).toBe('Остальные 15 000 ₽ держатся бронью, пока не доплатишь или не обновишь остаток.');
    });
    it('«Больше не нужно» — бронь закроется, остаток вернётся в «Свободно»', () => {
        expect(ownEffect(plan(), 10000, 'close')).toBe('Бронь закроется на 10 000 ₽ — остальные 15 000 ₽ вернутся в «Свободно».');
    });
    it('часть уже оплачена — бронь закроется на всё заплаченное, вернётся остаток после этой записи', () => {
        expect(ownEffect(plan({ linkedFactsAmount: 5000 }), 10000, 'close'))
            .toBe('Бронь закроется на 15 000 ₽ — остальные 10 000 ₽ вернутся в «Свободно».');
    });
    it('весь остаток — бронь оплачена; больше — лишнее уменьшает «Свободно»', () => {
        expect(ownEffect(plan(), 25000, 'later')).toBe('Бронь оплачена целиком.');
        expect(ownEffect(plan(), 26000, 'later')).toBe('Бронь оплачена; сверх неё — «Свободно» меньше на 1 000 ₽.');
    });
    it('у ожидания и без суммы — строки нет', () => {
        expect(ownEffect(plan({ priority: 'MEDIUM' }), 1000, 'later')).toBeNull();
        expect(ownEffect(plan(), null, 'later')).toBeNull();
    });
    it('бронь не позже сверки «Свободно» не держит — обещать нечего, строки нет (ревью Codex #235)', () => {
        expect(ownEffect(plan(), 10000, 'close', '2026-11-12')).toBeNull();
        expect(ownEffect(plan(), 10000, 'close', '2026-11-15')).toBeNull();
        expect(ownEffect(plan(), 10000, 'close', '2026-11-11')).toContain('вернутся в «Свободно»');
        expect(ownEffect(plan(), 10000, 'close', '2026-11-11', '2026-11-10')).toBeNull();
        expect(ownEffect(plan(), 10000, 'close', '2026-11-11', '2026-11-11')).toContain('вернутся в «Свободно»');
        expect(readFileSync('src/components/PlanFactSheet.tsx', 'utf8')).toContain('ownEffect(plan, amount, choice, checkpointDate, date, pocket)');
        expect(readFileSync('src/pages/Budget.tsx', 'utf8')).toContain('checkpointDate={anchor.loaded ? anchor.date : undefined}');
    });
    it('бронь за концом расчёта «Свободно» не держит — строки нет; без горизонта лист её не показывает (ревью Codex #235)', () => {
        expect(ownEffect(plan(), 10000, 'close', null, undefined, { horizonEnd: '2026-11-11', trajectory: [] })).toBeNull();
        expect(ownEffect(plan(), 10000, 'close', null, undefined, { horizonEnd: '2026-11-12', trajectory: [] })).toContain('вернутся в «Свободно»');
        expect(readFileSync('src/components/PlanFactSheet.tsx', 'utf8')).toContain('const effect = pocket ? ownEffect(');
        expect(readFileSync('src/components/PlanFactSheet.tsx', 'utf8')).toContain('trajectory: p.trajectory');
    });
    it('бронь после минимума траектории «Свободно» не поднимает — обещания «вернутся» нет (ревью Codex #235)', () => {
        const at = (trajectory: { date: string; balance: number }[]) => ({ horizonEnd: '2026-11-30', trajectory });
        // 10 000 сегодня, зарплата завтра, бронь 25 000 послезавтра: минимум — сегодня, закрытие брони его не поднимает.
        const afterMin = at([{ date: '2026-11-10', balance: 10000 }, { date: '2026-11-11', balance: 40000 }, { date: '2026-11-12', balance: 15000 }]);
        expect(ownEffect(plan(), 10000, 'close', null, '2026-11-10', afterMin)).toBe('Бронь закроется на 10 000 ₽ — «Свободно» меньше на 10 000 ₽.');
        // Минимум после брони — остаток возвращается целиком.
        const beforeMin = at([{ date: '2026-11-10', balance: 30000 }, { date: '2026-11-12', balance: 5000 }]);
        expect(ownEffect(plan(), 10000, 'close', null, '2026-11-10', beforeMin)).toBe('Бронь закроется на 10 000 ₽ — остальные 15 000 ₽ вернутся в «Свободно».');
        // Переплата после минимума — «Свободно» меньше на всю запись, а не на сверх брони.
        expect(ownEffect(plan(), 26000, 'later', null, '2026-11-10', afterMin)).toBe('Бронь оплачена; «Свободно» меньше на 26 000 ₽.');
        expect(ownEffect(plan(), 26000, 'later', null, '2026-11-10', beforeMin)).toBe('Бронь оплачена; сверх неё — «Свободно» меньше на 1 000 ₽.');
    });
    it('после неудачной отмены срок строки идёт заново — строка не повисает (ревью Codex #235)', () => {
        const toast = readFileSync('src/components/UndoToast.tsx', 'utf8');
        expect(toast).toContain('if (busy) return;');
        expect(toast).toContain('}, [busy, failed]);');
        expect(toast).not.toContain('busy || failed');
    });
    it('лист записи — Radix Dialog: фокус в окне, фон инертен (ревью Codex #235)', () => {
        expect(readFileSync('src/components/FormSheet.tsx', 'utf8')).toContain('<Dialog.Content');
    });
    it('у доходной брони — строки нет', () => {
        expect(ownEffect(plan({ type: 'INCOME' }), 10000, 'close')).toBeNull();
    });
});

/** S3-F6b: бронь с датой раньше сверки — когда ушли деньги, двумя кнопками и «Другая дата». */
describe('askDate', () => {
    it('«До — дата плана», «После — сегодня»', () => {
        expect(askDateChoices(plan({ date: '2026-11-08' }), '2026-11-19')).toEqual([
            { value: '2026-11-08', label: 'До — 8 нояб.' },
            { value: '2026-11-19', label: 'После — сегодня' },
        ]);
    });
    it('пояснение: до — «Свободно» не изменится, после — меньше на сумму; у дохода — больше', () => {
        expect(askDateNote(plan(), 600))
            .toBe('До — значит, они уже в остатке, и «Свободно» не изменится. После — «Свободно» станет меньше на 600 ₽.');
        expect(askDateNote(plan({ type: 'INCOME' }), 600)).toContain('станет больше на 600 ₽');
    });
});

/** Сторож: «Оплачено» раньше сверки — вопрос, а не поле даты; запись — к плану с closePlan. */
describe('форма записи к плану', () => {
    const src = readFileSync(new URL('../components/PlanFactSheet.tsx', import.meta.url), 'utf8');
    it('пишет к плану, с признаком «Больше не нужно» по правилу closePlanOf', () => {
        expect(src).toContain('createLinkedFact(attempts, plan.id');
        expect(src).toContain('const closePlan = closePlanOf(');
        expect(src).toContain('if (expectation && !closePlan)');
    });
    it('вопрос «до или после» — только при askDate', () => {
        expect(src).toMatch(/askDate \?[\s\S]*askDateChoices\(/);
    });
    it('у ожидания сумма изначально пустая (без подстановки «осталось») и при записи отдаёт Written с deleteEvent для UndoToast', () => {
        expect(src).toContain("useState(!expectation && rest > 0 ? String(rest) : '')");
        expect(src).toContain('expectationOwnEffect(plan, name, amount, today, checkpointDate, date, pocket)');
        expect(src).toContain('undo: () => deleteEvent(created.id)');
    });
});

describe('expectationOwnEffect — явная строка ожидания (пройденная дата, перерасход, доход, копилка)', () => {
    const exp = (over: Partial<FinancialEvent> = {}) => plan({
        priority: 'MEDIUM', plannedAmount: 8000, linkedFactsAmount: 0, date: '2026-11-16', description: 'Стоматолог', ...over,
    });
    const pocket = (trajectory: { date: string; balance: number }[], horizonEnd = '2026-11-30') => ({ horizonEnd, trajectory });
    const flat = pocket([{ date: '2026-11-12', balance: 50000 }, { date: '2026-11-16', balance: 42000 }]);

    it('будущее ожидание в рамках остатка — «Свободно» не изменится', () => {
        expect(expectationOwnEffect(exp(), 'Стоматолог', 3000, '2026-11-12', '2026-11-10', '2026-11-12', flat))
            .toEqual({ line: 'Трата встанет к ожиданию «Стоматолог» — «Свободно» не изменится.', after: '«Свободно» не изменилось.' });
    });

    it('запись сверх остатка будущего ожидания — лишнее сразу уменьшает «Свободно»', () => {
        const res = expectationOwnEffect(exp({ linkedFactsAmount: 6500 }), 'Стоматолог', 2500, '2026-11-12', '2026-11-10', '2026-11-12', flat);
        expect(res).toEqual({
            line: 'Трата встанет к ожиданию «Стоматолог» — «Свободно» меньше на 1 000 ₽.',
            after: '«Свободно» меньше на 1 000 ₽.',
        });
    });

    it('прошедшая дата ожидания — строка не держится, вся запись уменьшает «Свободно»', () => {
        const res = expectationOwnEffect(exp({ date: '2026-11-09', linkedFactsAmount: 0 }), 'Продукты', 1200, '2026-11-12', '2026-11-10', '2026-11-12', flat);
        expect(res).toEqual({
            line: 'Трата встанет к ожиданию «Продукты» — «Свободно» меньше на 1 200 ₽.',
            after: '«Свободно» меньше на 1 200 ₽.',
        });
    });

    it('запись датой до сверки к будущему ожиданию освобождает его часть; к прошедшему — ничего не меняет', () => {
        expect(expectationOwnEffect(exp(), 'Стоматолог', 1200, '2026-11-12', '2026-11-12', '2026-11-11', flat))
            .toEqual({ line: 'Трата встанет к ожиданию «Стоматолог» — «Свободно» больше на 1 200 ₽.', after: '«Свободно» больше на 1 200 ₽.' });
        expect(expectationOwnEffect(exp({ date: '2026-11-09' }), 'Продукты', 1200, '2026-11-12', '2026-11-12', '2026-11-11', flat))
            .toEqual({ line: 'Трата встанет к ожиданию «Продукты» — «Свободно» не изменится.', after: '«Свободно» не изменилось.' });
    });

    it('ожидание за концом расчёта или после минимума траектории — «Свободно» меньше на сумму записи', () => {
        const shortHorizon = pocket([{ date: '2026-11-12', balance: 50000 }], '2026-11-15');
        expect(expectationOwnEffect(exp(), 'Стоматолог', 1500, '2026-11-12', null, '2026-11-12', shortHorizon)?.after)
            .toBe('«Свободно» меньше на 1 500 ₽.');
        const minBefore = pocket([{ date: '2026-11-12', balance: 5000 }, { date: '2026-11-14', balance: 40000 }, { date: '2026-11-16', balance: 32000 }]);
        expect(expectationOwnEffect(exp(), 'Стоматолог', 1500, '2026-11-12', null, '2026-11-12', minBefore)?.after)
            .toBe('«Свободно» меньше на 1 500 ₽.');
    });

    it('доход и перевод в копилку называют целевую строку без обещания дельты «Свободно»', () => {
        expect(expectationOwnEffect(exp({ type: 'INCOME' }), 'Фриланс', 10000, '2026-11-12', null, '2026-11-12', flat))
            .toEqual({ line: 'Поступление встанет к ожиданию «Фриланс».', after: null });
        expect(expectationOwnEffect(exp({ type: 'FUND_TRANSFER', targetFundName: 'Отпуск' }), 'Отпуск', 5000, '2026-11-12', null, '2026-11-12', flat))
            .toEqual({ line: 'Перевод встанет к ожиданию «Отпуск».', after: null });
    });
});
