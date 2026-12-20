import { describe, it, expect } from 'vitest';
import {
    canContribute, canWithdraw, contributionsOf, emptyHint, freeLine, goalOrder, outOfPlanNote, paceLine, planLines, previewLine, termDate,
    type GoalContributions,
} from './fundPlan';
import type { FinancialEvent, PocketResponse, TargetFund, WishlistStatus } from '../types/api';

/** Суммы разделены неразрывным пробелом — в ожиданиях обычный. */
const sp = (s: string | null | undefined) => s?.replace(/[  ]/g, ' ') ?? null;
const lines = (l: { accent: string | null; note: string | null }) => ({ accent: sp(l.accent), note: sp(l.note) });

const f = (name: string, wishlistStatus: WishlistStatus | null, targetDate: string | null = null) => ({ name, wishlistStatus, targetDate });

const fund = (over: Partial<TargetFund>): TargetFund => ({
    id: 'otpusk', name: 'Отпуск', targetAmount: 64_000, currentBalance: 16_000, accountId: 'sav', status: 'FUNDING', priority: 1,
    targetDate: '2027-07-01', estimatedCompletionDate: null, purchaseType: 'SAVINGS', creditRate: null, creditTermMonths: null,
    wishlistStatus: null, reserve: false, ...over,
});

const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: Math.random().toString(36), date: '2026-12-25', categoryId: 'c', categoryName: 'Перевод в цель', type: 'FUND_TRANSFER',
    plannedAmount: 6_000, factAmount: null, status: 'PLANNED', priority: 'MEDIUM', description: 'Отпуск', rawInput: null,
    createdAt: '2026-12-01T00:00:00Z', targetFundId: 'otpusk', eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0,
    linkedFactsAmount: null, recurringRuleId: 'r1', recurringDayOfMonth: 25, ...over,
} as FinancialEvent);

describe('цель вне плана на «Целях» (Р8, ANO-218; срез 6, Ц15)', () => {
    it('обсуждаемая и отложенная — словами «Примерить покупку»', () => {
        expect(outOfPlanNote(f('Телефон', 'OPEN'))).toBe('копишь из «Примерить покупку» — пока обсуждается, вне плана');
        expect(outOfPlanNote(f('Египет', 'DISMISSED'))).toBe('копишь из «Примерить покупку» — отложена, вне плана');
    });

    it('решённая и обычная цель — без пометки: их взносы держит план', () => {
        expect(outOfPlanNote(f('Ноутбук', 'FIXED'))).toBeNull();
        expect(outOfPlanNote(f('Подушка', null))).toBeNull();
    });
});

describe('порядок «Целей»: по сроку, вне плана — в конце (срез 6, п. 6)', () => {
    it('ближний срок выше, без срока — после сроков, вне плана — последними; ответ сервера не переставлен', () => {
        const funds = [
            f('Египет', 'DISMISSED', '2026-12-20'), f('Подушка', null), f('Телефон', 'OPEN'),
            f('Ноутбук', 'FIXED', '2027-09-01'), f('Отпуск', null, '2027-07-01'), f('Машина', null),
        ];
        expect(goalOrder(funds).map(x => x.name))
            .toEqual(['Отпуск', 'Ноутбук', 'Подушка', 'Машина', 'Египет', 'Телефон']);
        expect(funds[0].name).toBe('Египет');
    });
});

describe('темп цели — не второй срок (Р9, ANO-219)', () => {
    it('месяц в дательном падеже и год, со строчной — это продолжение строки карточки', () => {
        expect(paceLine('2027-04-11')).toBe('в нынешнем темпе — к апрелю 2027');
        expect(paceLine('2028-03-01')).toBe('в нынешнем темпе — к марту 2028');
    });

    it('все двенадцать месяцев — дательный падеж, без «г.»', () => {
        const months = Array.from({ length: 12 }, (_, i) =>
            paceLine(`2027-${String(i + 1).padStart(2, '0')}-01`).replace('в нынешнем темпе — к ', ''));
        expect(months).toEqual([
            'январю 2027', 'февралю 2027', 'марту 2027', 'апрелю 2027', 'маю 2027', 'июню 2027',
            'июлю 2027', 'августу 2027', 'сентябрю 2027', 'октябрю 2027', 'ноябрю 2027', 'декабрю 2027',
        ]);
    });
});

describe('взносы цели — из строк журнала (срез 6, Ц14)', () => {
    const today = '2026-12-05';

    it('ближний незаплаченный взнос серии: сумма, день, в день зарплаты ли', () => {
        const events = [
            ev({ date: '2027-01-25', plannedAmount: 6_000 }),
            ev({ date: '2026-12-25' }),
            ev({ date: '2026-11-25', status: 'EXECUTED' }),
            ev({ id: 'zp', type: 'INCOME', targetFundId: undefined, recurringRuleId: 'zp', date: '2026-12-25', plannedAmount: 90_000 }),
        ];
        expect(contributionsOf(events, 'otpusk', today)).toEqual({ monthly: 6_000, day: 25, next: '2026-12-25', onIncomeDay: true });
    });

    it('не в день дохода — без «в день зарплаты»; день — по строке, когда правило его не прислало', () => {
        const events = [ev({ date: '2026-12-20', recurringDayOfMonth: null })];
        expect(contributionsOf(events, 'otpusk', today)).toEqual({ monthly: 6_000, day: 20, next: '2026-12-20', onIncomeDay: false });
    });

    it('взносов нет: разовый перевод, оплаченный, прошедший, чужой цели, факт — не взнос', () => {
        const events = [
            ev({ recurringRuleId: null }),
            ev({ status: 'EXECUTED' }),
            ev({ date: '2026-12-04' }),
            ev({ targetFundId: 'other' }),
            ev({ eventKind: 'FACT' }),
            ev({ type: 'EXPENSE' }),
        ];
        expect(contributionsOf(events, 'otpusk', today)).toBeNull();
    });

    it('день — по правилу серии: в феврале взнос 28-го, а день серии — 31-е', () => {
        expect(contributionsOf([ev({ date: '2027-02-28', recurringDayOfMonth: 31 })], 'otpusk', today)?.day).toBe(31);
    });

    it('сегодняшний незаплаченный взнос — ещё взнос', () => {
        expect(contributionsOf([ev({ date: today })], 'otpusk', today)?.next).toBe(today);
    });
});

describe('строки карточки цели (срез 6, Ц11–Ц15; S6-G1)', () => {
    const plan = { monthly: 6_000, day: 25, next: '2026-11-25', onIncomeDay: true };

    it('со взносами: «по 6 000 ₽ в месяц, 25-го — до 1 июля» и следующий взнос', () => {
        expect(lines(planLines(fund({}), plan))).toEqual({
            accent: 'по 6 000 ₽ в месяц, 25-го — до 1 июля',
            note: 'следующий взнос — 25 нояб., в день зарплаты; стоит в плане',
        });
        expect(sp(planLines(fund({}), { ...plan, onIncomeDay: false }).note)).toBe('следующий взнос — 25 нояб.; стоит в плане');
    });

    it('без взносов — срок, «взносов в плане нет» и темп, если он есть', () => {
        expect(lines(planLines(fund({ estimatedCompletionDate: '2028-03-10' }), null)))
            .toEqual({ accent: null, note: 'до 1 июля · взносов в плане нет · в нынешнем темпе — к марту 2028' });
        expect(lines(planLines(fund({ targetDate: null }), null))).toEqual({ accent: null, note: 'взносов в плане нет' });
    });

    it('без суммы цели — о взносах молчит, срок остаётся (старая карточка писала «Срок: …» всегда)', () => {
        expect(lines(planLines(fund({ targetAmount: null }), null))).toEqual({ accent: null, note: 'до 1 июля' });
        expect(lines(planLines(fund({ targetAmount: 0, targetDate: null, estimatedCompletionDate: '2028-03-10' }), null)))
            .toEqual({ accent: null, note: null });
    });

    it('достигнута — «Цель достигнута»; вне плана — пометка «Примерить покупку», даже со взносами', () => {
        expect(lines(planLines(fund({ status: 'REACHED' }), plan))).toEqual({ accent: null, note: 'Цель достигнута' });
        expect(sp(planLines(fund({ wishlistStatus: 'OPEN' }), plan).note)).toBe('копишь из «Примерить покупку» — пока обсуждается, вне плана');
    });
});

describe('«Поставить взносы» у карточки (срез 6, п. 2)', () => {
    it('у цели в плане с суммой и без взносов', () => {
        expect(canContribute(fund({}), null, 'main')).toBe(true);
        expect(canContribute(fund({ targetDate: null }), null, 'main')).toBe(true); // без срока — лист правки спросит срок
        expect(canContribute(fund({ accountId: 'deposit' }), null, 'main')).toBe(true);
        expect(canContribute(fund({ accountId: null }), null, null)).toBe(true); // счета не пришли — без счёта не «основная»
    });

    it('нет: взносы уже стоят, достигнута, вне плана, кредит, НЗ, без суммы, на основной карте', () => {
        expect(canContribute(fund({}), { monthly: 1, day: 1, next: '2026-12-25', onIncomeDay: false }, 'main')).toBe(false);
        expect(canContribute(fund({ status: 'REACHED' }), null, 'main')).toBe(false);
        expect(canContribute(fund({ wishlistStatus: 'DISMISSED' }), null, 'main')).toBe(false);
        expect(canContribute(fund({ purchaseType: 'CREDIT' }), null, 'main')).toBe(false);
        expect(canContribute(fund({ reserve: true }), null, 'main')).toBe(false);
        expect(canContribute(fund({ targetAmount: null }), null, 'main')).toBe(false);
        expect(canContribute(fund({ targetAmount: 0 }), null, 'main')).toBe(false);
        expect(canContribute(fund({ accountId: 'main' }), null, 'main')).toBe(false); // бэк ответил бы 400
    });
});

const c = (over: Partial<GoalContributions>): GoalContributions => ({
    monthly: 8_000, day: 25, onIncomeDay: true, count: 8, first: '2026-11-25', last: '2027-06-25', lastAmount: 8_000, ...over,
});

describe('строка взносов листа — с бэка, словами (срез 6, п. 7; S6-G2)', () => {
    it('«По 8 000 ₽ в месяц, 25-го — в день зарплаты, 8 взносов до 25 июня.»', () => {
        expect(sp(previewLine(c({})))).toBe('По 8 000 ₽ в месяц, 25-го — в день зарплаты, 8 взносов до 25 июня.');
    });

    it('не в день дохода — без «в день зарплаты»; число взносов склоняется', () => {
        expect(sp(previewLine(c({ onIncomeDay: false, count: 3, day: 1, last: '2027-02-01' }))))
            .toBe('По 8 000 ₽ в месяц, 1-го, 3 взноса до 1 февраля.');
        expect(sp(previewLine(c({ count: 21 })))).toContain('21 взнос до');
    });

    it('один взнос — его сумма и день', () => {
        expect(sp(previewLine(c({ count: 1, lastAmount: 64_000, first: '2026-12-25', last: '2026-12-25' }))))
            .toBe('Один взнос — 64 000 ₽ 25 дек., в день зарплаты.');
    });

    it('взносов не будет — честно', () => {
        expect(sp(previewLine(c({ count: 0, first: null, last: null }))))
            .toBe('Взносов не будет: копить уже нечего или до срока нет дня взноса.');
    });
});

describe('строка о «Свободно» у новой цели (срез 6, п. 7; S6-G2)', () => {
    it('первый взнос в день зарплаты — «Свободно» до неё не изменится, до следующей — меньше', () => {
        expect(sp(freeLine(c({}), '2026-11-25', '2026-12-25'))).toBe(
            '«Свободно» до 25 нояб. не изменится: первый взнос — 25 нояб., в день зарплаты. До 25 дек. свободных будет на 8 000 меньше.');
    });

    it('первый взнос раньше дохода — «Свободно» до него меньше', () => {
        expect(sp(freeLine(c({ first: '2026-11-20', onIncomeDay: false }), '2026-11-25', '2026-12-25')))
            .toBe('«Свободно» до 25 нояб. станет на 8 000 меньше: первый взнос — 20 нояб.');
    });

    it('один взнос — его сумма', () => {
        expect(sp(freeLine(c({ count: 1, lastAmount: 64_000, first: '2026-11-20' }), '2026-11-25', null)))
            .toBe('«Свободно» до 25 нояб. станет на 64 000 меньше: первый взнос — 20 нояб.');
    });

    it('первый взнос после второго дохода или второго срока нет — одна фраза', () => {
        expect(sp(freeLine(c({ first: '2027-01-25' }), '2026-11-25', '2026-12-25')))
            .toBe('«Свободно» до 25 нояб. не изменится: первый взнос — 25 янв.');
        expect(sp(freeLine(c({}), '2026-11-25', null))).toBe('«Свободно» до 25 нояб. не изменится: первый взнос — 25 нояб., в день зарплаты.');
    });

    it('взносов нет — строки нет', () => {
        expect(sp(freeLine(c({ count: 0, first: null }), '2026-11-25', '2026-12-25'))).toBeNull();
        expect(sp(freeLine(c({ count: 0 }), '2026-11-25', '2026-12-25'))).toBeNull();
    });
});

describe('срок чипами «полгода · год» (срез 6, п. 7)', () => {
    it('месяцы вперёд от сегодня; конец месяца — последним днём короткого', () => {
        expect(termDate('2026-12-05', 6)).toBe('2027-06-05');
        expect(termDate('2026-12-05', 12)).toBe('2027-12-05');
        expect(termDate('2026-08-31', 6)).toBe('2027-02-28');
    });
});

describe('подсказка «Целей» у нового человека (срез 6, п. 9; S6-G3)', () => {
    const p = (pocket: number) => ({ pocket, buffer: 0, minPoint: { balance: 1 }, horizon: { endDate: '2026-11-25' } }) as PocketResponse;

    it('«После плана до 25 нояб. остаётся 17 000 ₽»', () => {
        expect(sp(emptyHint(p(17_000)))).toBe('После плана до 25 нояб. остаётся 17 000 ₽');
    });

    it('нехватка — подсказки нет: откладывать не из чего', () => {
        expect(sp(emptyHint(p(-1_600)))).toBeNull();
        // до дохода плюс, а дальше провал — откладывать тоже не из чего
        expect(sp(emptyHint({ ...p(17_000), minPoint: { balance: -500 } } as PocketResponse))).toBeNull();
        expect(sp(emptyHint(null))).toBeNull();
    });
});

describe('«Снять» у карточки (хвост спринта 9)', () => {
    it('есть деньги и они двигаются: без счёта, на своём счёте, достигнутая, НЗ на своём счёте', () => {
        expect(canWithdraw(fund({ currentBalance: 1, accountId: null }), 'main')).toBe(true);
        expect(canWithdraw(fund({ currentBalance: 1, accountId: 'deposit' }), 'main')).toBe(true);
        expect(canWithdraw(fund({ currentBalance: 1, status: 'REACHED' }), 'main')).toBe(true);
        expect(canWithdraw(fund({ currentBalance: 1, reserve: true, accountId: 'deposit' }), null)).toBe(true);
    });

    it('нет: пусто, НЗ на основной — уровень, цель на основной карте — переводов не берёт', () => {
        expect(canWithdraw(fund({ currentBalance: 0 }), 'main')).toBe(false);
        expect(canWithdraw(fund({ currentBalance: 1, reserve: true, accountId: null }), 'main')).toBe(false);
        expect(canWithdraw(fund({ currentBalance: 1, accountId: 'main' }), 'main')).toBe(false);
    });
});
