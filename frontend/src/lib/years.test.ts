/**
 * «На годы вперёд» (срез 6, пп. 19–23; S6-YA, S6-YM, S6-YE): фразы, «Только план», лист месяца, примеренное.
 * Числа — из `GET /strategy/timeline`, как есть: прогноз и разброс считает бэк.
 */
import { describe, expect, it } from 'vitest';
import type { BreakdownItemDto, StrategyTimelinePointDto } from '../types/api';
import {
    ahead, belowThreshold, bigPhrase, capitalPhrase, hasForecast, lowestPhrase, monthSheet, monthWord, planOnly,
    triedEntries, triedLabel, triedCapital,
} from './years';

/** Неразрывные пробелы fmtNum — обычными, чтобы сравнивать строки. */
const plain = (s: string | null | undefined) => (s ?? '').replace(/[  ]/g, ' ');

const item = (category: string, amount: number, isRecurring = false, isPredicted = false): BreakdownItemDto =>
    ({ category, amount, isRecurring, isPredicted });

function point(yearMonth: string, phase: StrategyTimelinePointDto['phase'], balance: number, o: Partial<StrategyTimelinePointDto> = {}): StrategyTimelinePointDto {
    return {
        yearMonth, phase, balance, income: 0, expense: 0, nettoFlow: 0,
        balanceConfirmed: balance, balanceLow: balance, balanceHigh: balance,
        capital: 1_420_000, assets: 5_000_000, liabilities: 3_600_000,
        breakdown: { incomeItems: [], expenseItems: [] }, ...o,
    };
}

/** Ноябрь 2026 — сейчас; дальше 36 месяцев. Остаток в марте 2027 — 9 000, ниже НЗ 20 000; в июле — отпуск. */
function timeline(): StrategyTimelinePointDto[] {
    const pts = [point('2026-10', 'PAST', 30_000), point('2026-11', 'CURRENT', 40_000)];
    for (let k = 1; k <= 36; k++) {
        const m = 11 + k;   // ноябрь — 11-й месяц, k-й будущий — следом
        const ym = `${2026 + Math.floor((m - 1) / 12)}-${String(((m - 1) % 12) + 1).padStart(2, '0')}`;
        pts.push(point(ym, 'FUTURE', 40_000 + k * 1_000, { capital: 1_420_000 + k * 10_667,
            breakdown: { incomeItems: [item('Зарплата', 80_000, true)], expenseItems: [item('Аренда', 25_000, true), item('Продукты', 24_000, false, true)] } }));
    }
    const mar = pts.find(p => p.yearMonth === '2027-03')!;
    mar.balance = 9_000; mar.balanceLow = 2_000; mar.balanceHigh = 16_000; mar.balanceConfirmed = 33_000;
    mar.breakdown = { incomeItems: [item('Зарплата', 80_000, true)],
        expenseItems: [item('Аренда', 25_000, true), item('Страховка', 24_000), item('Продукты', 24_000, false, true)] };
    const jul = pts.find(p => p.yearMonth === '2027-07')!;
    jul.balance = 14_000;
    jul.breakdown = { incomeItems: [], expenseItems: [item('Отпуск', 64_000), item('Связь', 800)] };
    return pts;
}

describe('месяц словом', () => {
    it('в пределах года — без года, дальше — с годом; падежи для «в марте» и «журнал марта»', () => {
        expect(monthWord('2027-03', '2026-11')).toBe('март');
        expect(monthWord('2027-11', '2026-11')).toBe('ноябрь');
        expect(monthWord('2027-12', '2026-11')).toBe('декабрь 2027');
        expect(monthWord('2027-03', '2026-11', 'prep')).toBe('марте');
        expect(monthWord('2027-05', '2026-11', 'prep')).toBe('мае');
        expect(monthWord('2027-03', '2026-11', 'gen')).toBe('марта');
        expect(monthWord('2028-08', '2026-11', 'gen')).toBe('августа 2028');
    });
});

describe('горизонт «Год · 3 года»', () => {
    it('год — сейчас и 12 месяцев вперёд, три года — 36; прошлое не входит', () => {
        const pts = timeline();
        const y = ahead(pts, 'year')!;
        expect(y.now.yearMonth).toBe('2026-11');
        expect(y.months.map(p => p.yearMonth)).toEqual(pts.slice(2, 14).map(p => p.yearMonth));
        expect(ahead(pts, 'three')!.months).toHaveLength(36);
    });

    it('без текущего месяца — нечего показывать', () => {
        expect(ahead([point('2026-10', 'PAST', 1)], 'year')).toBeNull();
    });
});

describe('фраза о капитале (п. 19)', () => {
    it('через год — около, с округлением до тысяч, и прирост со знаком', () => {
        const { now, months } = ahead(timeline(), 'year')!;
        const f = capitalPhrase(now, months, 'year', true);
        expect(plain(f.lead)).toBe('Через год капитал — около 1 548 000: +128 000.');
        expect(plain(f.rest)).toBe('Сейчас 1 420 000: что есть минус что должен, по плану и обычным тратам.');
    });

    it('три года — «через 3 года»; убыль — минусом', () => {
        const pts = timeline().map(p => (p.phase === 'FUTURE' ? { ...p, capital: 1_300_000 } : p));
        const { now, months } = ahead(pts, 'three')!;
        expect(plain(capitalPhrase(now, months, 'three', true).lead)).toBe('Через 3 года капитал — около 1 300 000: −120 000.');
    });

    it('не меняется — «как сейчас», без «+0»', () => {
        const pts = timeline().map(p => (p.phase === 'FUTURE' ? { ...p, capital: 1_420_300 } : p));
        const { now, months } = ahead(pts, 'year')!;
        expect(plain(capitalPhrase(now, months, 'year', true).lead)).toBe('Через год капитал — около 1 420 000, как сейчас.');
    });

    it('без прогноза обычных трат — «если план не изменится», сейчас — с «Денег» (S6-YE)', () => {
        const { now, months } = ahead(timeline(), 'year')!;
        const f = capitalPhrase(now, months, 'year', false);
        expect(plain(f.lead)).toBe('Через год капитал — около 1 548 000, если план не изменится.');
        expect(plain(f.rest)).toBe('Сейчас 1 420 000 — с «Денег»: что есть минус что должен.');
    });
});

describe('самый низкий остаток (п. 19)', () => {
    it('месяц, сумма, ниже НЗ — песком; что в нём — самое крупное без прогноза', () => {
        const { months } = ahead(timeline(), 'year')!;
        const f = lowestPhrase(months, 20_000, '2026-11')!;
        expect(plain(f.lead)).toBe('Самый низкий остаток — март, 9 000: ниже НЗ.');
        expect(f.sand).toBe(true);
        expect(plain(f.rest)).toBe('В марте — Страховка 24 000.');
    });

    it('что в нём: разового нет — самое крупное из повторов', () => {
        const pts = timeline().map(p => (p.yearMonth === '2027-03'
            ? { ...p, breakdown: { incomeItems: [], expenseItems: [item('Аренда', 25_000, true), item('Связь', 800, true)] } } : p));
        expect(plain(lowestPhrase(ahead(pts, 'year')!.months, 0, '2026-11')!.rest)).toBe('В марте — Аренда 25 000.');
    });

    it('не ниже НЗ — без пометки и без песка', () => {
        const { months } = ahead(timeline(), 'year')!;
        const f = lowestPhrase(months, 5_000, '2026-11')!;
        expect(plain(f.lead)).toBe('Самый низкий остаток — март, 9 000.');
        expect(f.sand).toBe(false);
    });

    it('ровно НЗ — не ниже', () => {
        const { months } = ahead(timeline(), 'year')!;
        expect(lowestPhrase(months, 9_000, '2026-11')!.sand).toBe(false);
    });

    it('НЗ не задан, остаток меньше нуля — «ниже нуля», песком', () => {
        const pts = timeline().map(p => (p.yearMonth === '2027-03' ? { ...p, balance: -9_000 } : p));
        const f = lowestPhrase(ahead(pts, 'year')!.months, 0, '2026-11')!;
        expect(plain(f.lead)).toBe('Самый низкий остаток — март, −9 000: ниже нуля.');
        expect(f.sand).toBe(true);
    });

    it('в месяце нет трат без прогноза — только первая строка', () => {
        const pts = timeline().map(p => (p.yearMonth === '2027-03'
            ? { ...p, breakdown: { incomeItems: [], expenseItems: [item('Продукты', 24_000, false, true)] } } : p));
        expect(lowestPhrase(ahead(pts, 'year')!.months, 0, '2026-11')!.rest).toBeNull();
    });

    it('нет месяцев — нет фразы', () => {
        expect(lowestPhrase([], 0, '2026-11')).toBeNull();
    });

    it('остаток ровный — «самого низкого» нет, у нового человека без плана фразы нет', () => {
        const flat = ahead(timeline(), 'year')!.months.map(p => ({ ...p, balance: 0 }));
        expect(lowestPhrase(flat, 0, '2026-11')).toBeNull();
        // ровный, но ниже НЗ — фраза нужна: месяц ниже подушки
        expect(plain(lowestPhrase(flat, 20_000, '2026-11')!.lead)).toBe('Самый низкий остаток — декабрь, 0: ниже НЗ.');
    });
});

describe('крупное впереди (п. 19)', () => {
    it('самая крупная разовая трата горизонта — без повтора и без прогноза; «на картах» того месяца', () => {
        const { months } = ahead(timeline(), 'year')!;
        const f = bigPhrase(months, '2026-11')!;
        expect(plain(f.lead)).toBe('Отпуск в июле — 64 000.');
        expect(plain(f.rest)).toBe('В июле на картах 14 000.');
    });

    it('повтор, прогноз и взносы в цели — не крупное разовое', () => {
        const pts = timeline().map(p => (p.phase === 'FUTURE' ? { ...p, breakdown: { incomeItems: [], expenseItems: [
            item('Аренда', 90_000, true), item('Продукты', 90_000, false, true), item('Взносы в копилки', 90_000)] } } : p));
        expect(bigPhrase(ahead(pts, 'year')!.months, '2026-11')).toBeNull();
    });

    it('мелочь — не крупное: меньше четверти средней траты месяца', () => {
        const pts = timeline().map(p => (p.phase === 'FUTURE' ? { ...p, expense: 100_000,
            breakdown: { incomeItems: [], expenseItems: [item('Аренда', 25_000, true), item('Подарок', 24_999)] } } : p));
        expect(bigPhrase(ahead(pts, 'year')!.months, '2026-11')).toBeNull();
        const edge = pts.map(p => (p.yearMonth === '2027-02' ? { ...p, breakdown: { incomeItems: [], expenseItems: [item('Подарок', 25_000)] } } : p));
        expect(plain(bigPhrase(ahead(edge, 'year')!.months, '2026-11')!.lead)).toBe('Подарок в феврале — 25 000.');
    });
});

describe('«Только план, без обычных трат» (п. 22)', () => {
    it('остаток — по планам, разброса нет, прогноз ушёл из разбивки и из «уйдёт»', () => {
        const mar = timeline().find(p => p.yearMonth === '2027-03')!;
        const p = planOnly({ ...mar, expense: 73_000 });
        expect(p.balance).toBe(33_000);
        expect(p.balanceLow).toBeNull();
        expect(p.balanceHigh).toBeNull();
        expect(p.expense).toBe(49_000);
        expect(p.breakdown!.expenseItems.map(i => i.category)).toEqual(['Аренда', 'Страховка']);
        // Будущий капитал бэка идёт за остатком с прогнозом (#277): без прогноза — выше на столько же.
        expect(p.capital).toBe(mar.capital + 24_000);
        expect(p.liabilities).toBe(mar.liabilities);
    });

    it('капитал текущего месяца — с «Денег», без прогноза не меняется', () => {
        const now = point('2026-11', 'CURRENT', 40_000, { balanceConfirmed: 45_000 });
        expect(planOnly(now).capital).toBe(now.capital);
    });

    it('прошлый месяц не трогается', () => {
        const past = point('2026-10', 'PAST', 30_000, { balanceConfirmed: null });
        expect(planOnly(past)).toBe(past);
    });

    it('прогноз есть, когда хоть один месяц расходится с планом', () => {
        expect(hasForecast(timeline())).toBe(true);
        expect(hasForecast(timeline().map(p => ({ ...p, balanceConfirmed: p.balance })))).toBe(false);
    });
});

describe('«Капитал не ниже» (п. 22)', () => {
    it('ниже порога — да, ровно на пороге — нет, порога нет — ничего', () => {
        expect(belowThreshold(1_449_999, 1_450_000)).toBe(true);
        expect(belowThreshold(1_450_000, 1_450_000)).toBe(false);
        expect(belowThreshold(-5_000, null)).toBe(false);   // капитал в минусе, порога нет — не песок
    });
});

describe('лист месяца (п. 21, S6-YM)', () => {
    const mar = () => timeline().find(p => p.yearMonth === '2027-03')!;

    it('на картах на конец, ниже НЗ, разброс; придёт и уйдёт по категориям; капитал — есть и должен; журнал марта', () => {
        const s = monthSheet({ ...mar(), income: 80_000, expense: 73_000 }, 20_000, '2026-11', true);
        expect(s.title).toBe('Март 2027');
        expect(plain(s.cards)).toBe('9 000');
        expect(plain(s.note)).toBe('ниже НЗ — 20 000. Разброс прогноза: 2 000 – 16 000.');
        expect(plain(s.income.total)).toBe('80 000');
        expect(s.income.items.map(i => [i.name, plain(i.amount), i.sub, i.repeat])).toEqual([['Зарплата', '80 000', null, true]]);
        expect(s.expense.items.map(i => [i.name, plain(i.amount), i.sub, i.repeat])).toEqual([
            ['Аренда', '25 000', null, true], ['Страховка', '24 000', null, false], ['Продукты', '~24 000', 'прогноз', false]]);
        expect(plain(s.capital.total)).toBe('1 462 668');
        expect(plain(s.capital.have)).toBe('5 062 668');
        expect(plain(s.capital.owe)).toBe('3 600 000');
        expect(s.journal).toEqual({ to: '/budget?date=2027-03-01', label: 'Открыть журнал марта' });
    });

    it('без разброса и выше НЗ — строки под суммой нет', () => {
        const s = monthSheet({ ...mar(), balance: 30_000 }, 20_000, '2026-11', false);
        expect(s.note).toBeNull();
    });

    it('ниже нуля — «ниже нуля», и при заданном НЗ: как фраза и столбик', () => {
        expect(monthSheet({ ...mar(), balance: -5_000 }, 20_000, '2026-11', false).note).toBe('ниже нуля.');
    });

    it('месяц дальше года — журнал с годом', () => {
        const p = timeline().find(p => p.yearMonth === '2028-08')!;
        expect(monthSheet(p, 0, '2026-11', true).journal.label).toBe('Открыть журнал августа 2028');
    });
});

describe('примеренное пунктиром (п. 20)', () => {
    const items = [
        { id: 'phone', kind: 'WISHLIST' as const, name: 'Телефон', status: 'OPEN' as const, convertedTo: null },
        { id: 'boots', kind: 'WISHLIST' as const, name: 'Ботинки', status: 'FIXED' as const, convertedTo: null },
        { id: 'trip', kind: 'SAVINGS' as const, name: 'Поездка', status: 'OPEN' as const, convertedTo: null },
        { id: 'tv', kind: 'CREDIT' as const, name: 'Телевизор', status: 'OPEN' as const, convertedTo: { kind: 'FUND' as const, id: 'x' } },
        { id: 'bike', kind: 'WISHLIST' as const, name: 'Велосипед', status: 'DISMISSED' as const, convertedTo: null },
    ];

    it('из черновика — включённые с датой и «а если»; решённое и сконвертированное — уже в плане', () => {
        const draft = {
            enabled: [
                { ref: { type: 'EVENT' as const, id: 'phone' }, amount: 30_000, date: '2026-12-10' },
                { ref: { type: 'EVENT' as const, id: 'boots' }, amount: 12_000, date: '2026-12-10' },
                { ref: { type: 'FUND' as const, id: 'trip' }, amount: 80_000, date: '' },
                { ref: { type: 'FUND' as const, id: 'tv' }, amount: 50_000, date: '2027-01-10', creditRate: 18, creditTermMonths: 12 },
                { ref: { type: 'EVENT' as const, id: 'gone' }, amount: 1, date: '2027-01-10' },
                { ref: { type: 'EVENT' as const, id: 'bike' }, amount: 40_000, date: '2027-01-10' },
            ],
            adhoc: [{ ref: null, amount: 15_000, date: '2026-12-01' }],
        };
        expect(triedEntries(draft, items, '2026-11-20').map(e => ({ ...e, name: plain(e.name) }))).toEqual([
            { name: 'Телефон', body: { kind: 'WISHLIST', amount: 30_000, targetDate: '2026-12-10' } },
            { name: 'а если 15 000', body: { kind: 'WISHLIST', amount: 15_000, targetDate: '2026-12-01' } },
        ]);
    });

    it('покупка до конца этого месяца — на 1-е следующего: иначе бэк не даст дельты, а подпись останется', () => {
        const draft = {
            enabled: [{ ref: { type: 'EVENT' as const, id: 'phone' }, amount: 30_000, date: '2026-11-25' }],
            adhoc: [{ ref: null, amount: 15_000, date: '2026-11-30' }],
        };
        expect(triedEntries(draft, items, '2026-11-20').map(e => e.body.targetDate)).toEqual(['2026-12-01', '2026-12-01']);
    });

    it('кредит без своих ставки и срока в черновике — с хотелкиными', () => {
        const draft = { enabled: [{ ref: { type: 'FUND' as const, id: 'trip' }, amount: 80_000, date: '2027-01-10' }], adhoc: [] };
        expect(triedEntries(draft, [{ ...items[2], kind: 'CREDIT', rate: 12, termMonths: 6 }], '2026-11-20')[0].body)
            .toEqual({ kind: 'CREDIT', amount: 80_000, targetDate: '2027-01-10', rate: 12, termMonths: 6 });
    });

    it('кредит — со ставкой и сроком; прошедшая дата — на 1-е следующего месяца, как на примерке', () => {
        const draft = { enabled: [{ ref: { type: 'FUND' as const, id: 'trip' }, amount: 80_000, date: '2026-11-01', creditRate: 18, creditTermMonths: 12 }], adhoc: [] };
        expect(triedEntries(draft, [{ ...items[2], kind: 'CREDIT' }], '2026-11-20')[0].body)
            .toEqual({ kind: 'CREDIT', amount: 80_000, targetDate: '2026-12-01', rate: 18, termMonths: 12 });
    });

    it('способ из «Решить»: хотелка «Частями» — кредит, «Копить» — копилка, кредит «Разом» — трата', () => {
        const parts = { enabled: [{ ref: { type: 'EVENT' as const, id: 'phone' }, amount: 30_000, date: '2026-12-10', creditRate: 0, creditTermMonths: 6 }], adhoc: [] };
        expect(triedEntries(parts, items, '2026-11-20')[0].body).toEqual({ kind: 'CREDIT', amount: 30_000, targetDate: '2026-12-10', rate: 0, termMonths: 6 });
        const save = { enabled: [{ ref: { type: 'EVENT' as const, id: 'phone' }, amount: 30_000, date: '2027-02-28', stretchMonths: 3 }], adhoc: [] };
        expect(triedEntries(save, items, '2026-11-20')[0].body.kind).toBe('SAVINGS');
        const once = { enabled: [{ ref: { type: 'FUND' as const, id: 'trip' }, amount: 80_000, date: '2027-01-10', stretchMonths: 0 }], adhoc: [] };
        expect(triedEntries(once, [{ ...items[2], kind: 'SAVINGS' }], '2026-11-20')[0].body.kind).toBe('WISHLIST');
    });

    it('подпись: одно — по имени, несколько — «и ещё N»', () => {
        expect(triedLabel(['Телефон'])).toBe('с примеркой «Телефон»');
        expect(triedLabel(['Телефон', 'Ноутбук', 'а если 15 000'])).toBe('с примеркой «Телефон» и ещё 2');
    });

    it('капитал с примеренным: дельта копится с месяца покупки; нет примеренного — нет линии', () => {
        const months = [point('2026-12', 'FUTURE', 0, { capital: 100 }), point('2027-01', 'FUTURE', 0, { capital: 100 }), point('2027-02', 'FUTURE', 0, { capital: 100 })];
        expect(triedCapital(months, [])).toBeNull();
        expect(triedCapital([], [[{ monthIndex: 0, accountDelta: -1, capitalDelta: -1 }]])).toBeNull();
        expect(triedCapital(months, [[{ monthIndex: 1, accountDelta: -30, capitalDelta: -30 }], [{ monthIndex: 2, accountDelta: -5, capitalDelta: -5 }]]))
            .toEqual([100, 70, 65]);
    });
});
