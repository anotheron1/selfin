import { describe, expect, it } from 'vitest';
import {
    addDays, amountLimit, annuity, cumOn, dateFits, dateFull, decide, decidedLine, defaultWay, nextMonthDay, paydayOf, requestTry, whenChip, whenLimits, whenOptions, wishLine, onceCum,
    plus, saveDate, saveText, without, amountText as amountRaw, totalText as totalRaw, whenText as whenRaw,
} from './tryOn';

/** fmtNum держит число неразрывными пробелами — в ожиданиях они обычные. */
const sp = (s: string) => s.replace(/ /g, ' ');
const amountText = (...a: Parameters<typeof amountRaw>) => sp(amountRaw(...a));
const whenText = (...a: Parameters<typeof whenRaw>) => sp(whenRaw(...a));
const totalText = (...a: Parameters<typeof totalRaw>) => sp(totalRaw(...a));

/**
 * Числа досок S6-PD2 и S6-PD2B: срок «до 25 дек.», НЗ 10 000, «Свободно» без «Телефона» — 38 000; «Телефон» 30 000 на
 * 26 нояб. — останется 8 000; 45 000 — 24 дек. не хватит 7 000; влезает до 38 000 — или позже, с 26 дек.
 * Остаток без хотелки: до зарплаты 25 нояб. — 60 000, в день зарплаты — 120 000, к 24 дек. тает до 48 000 (самый низкий),
 * 25 дек. — 50 000; после срока — хвост, он в «Свободно» не входит.
 */
const dates: string[] = [];
for (let d = '2026-11-20'; d <= '2026-12-31'; d = addDays(d, 1)) dates.push(d);
const rest = dates.map(d => {
    if (d < '2026-11-25') return 60_000;
    if (d <= '2026-12-24') {
        const k = (Date.parse(d) - Date.parse('2026-11-25')) / 86_400_000;   // 0..29
        return 120_000 - (72_000 * k) / 29;   // 120 000 → 48 000
    }
    if (d === '2026-12-25') return 50_000;
    return 5_000;   // хвост после срока ниже всех — не считается
});
const END = '2026-12-25';
const NZ = 10_000;
const TOMORROW = '2026-11-21';
const once = (amount: number, date: string) =>
    decide({ dates, rest, unit: onceCum(dates, 1, date), end: END, buffer: NZ, amount, date, tomorrow: TOMORROW });

describe('зоны «Решить»: наибольшая сумма и первый день (S6-PD2, S6-PD2B)', () => {
    it('30 000 на 26 нояб. влезает: останется 8 000, больше 38 000 — не хватит', () => {
        const v = once(30_000, '2026-11-26');
        expect(v.fits).toBe(true);
        expect(v.free).toBe(8_000);
        expect(v.max).toBe(38_000);
    });

    it('45 000 не влезает: 24 дек. не хватит 7 000; влезает до 38 000 или с 26 дек.', () => {
        const v = once(45_000, '2026-11-26');
        expect(v.fits).toBe(false);
        expect(v.free).toBe(-7_000);
        expect(v.minDate).toBe('2026-12-24');
        expect(v.max).toBe(38_000);
        expect(v.firstDay).toBe('2026-12-26');
    });

    it('на границе — влезает: ровно 38 000 оставляет 0', () => {
        const v = once(38_000, '2026-11-26');
        expect(v.fits).toBe(true);
        expect(v.free).toBe(0);
    });

    it('первый день: с низким остатком до зарплаты раньше не влезает', () => {
        // до зарплаты остаток 30 000 — 20 000 сверх НЗ, 30 000 не влезает; с 25 нояб. — влезает
        const low = rest.map((b, i) => (dates[i] < '2026-11-25' ? 30_000 : b));
        const v = decide({ dates, rest: low, unit: onceCum(dates, 1, '2026-11-22'), end: END, buffer: NZ, amount: 30_000, date: '2026-11-22', tomorrow: TOMORROW });
        expect(v.fits).toBe(false);
        expect(v.firstDay).toBe('2026-11-25');
    });

    it('самый низкий остаток и без хотелки ниже НЗ — ничего не влезает, наибольшая сумма 0', () => {
        const gap = rest.map(b => b - 50_000);
        const v = decide({ dates, rest: gap, unit: onceCum(dates, 1, '2026-11-26'), end: END, buffer: NZ, amount: 1_000, date: '2026-11-26', tomorrow: TOMORROW });
        expect(v.max).toBe(0);
        expect(v.fits).toBe(false);
        expect(v.firstDay).toBe('2026-12-26');
    });

    it('покупка позже срока «Свободно» не трогает: любая влезает', () => {
        const v = once(500_000, '2027-01-10');
        expect(v.fits).toBe(true);
        expect(v.max).toBeNull();
        expect(v.free).toBe(38_000);
    });

    it('дельта строки по дням из ответа примерки вычитается, график — масштабом дельты', () => {
        const fitted = plus(rest, onceCum(dates, 30_000, '2026-11-26'));
        const cum = cumOn(dates, [{ date: '2026-11-26', delta: -30_000 }]);
        without(fitted, cum).forEach((b, i) => expect(b).toBeCloseTo(rest[i], 6));
        // «Частями»: дельта на 1 ₽ — та же форма; 60 000 — вдвое ниже
        const unit = cumOn(dates, [{ date: '2026-12-26', delta: -2750.4 / 30_000 }, { date: '2026-12-01', delta: -2750.4 / 30_000 }]);
        const v = decide({ dates, rest, unit, end: END, buffer: NZ, amount: 60_000, date: null, tomorrow: TOMORROW });
        expect(v.balances[dates.indexOf('2026-12-01')]).toBeCloseTo(rest[dates.indexOf('2026-12-01')] - 5500.8, 6);
        expect(v.firstDay).toBeNull();
    });
});

describe('предел «Сколько»', () => {
    it('вдвое от суммы хотелки', () => expect(amountLimit(30_000, 38_000)).toEqual({ limit: 60_000, why: 'вдвое от суммы' }));
    it('без суммы — вдвое от «Свободно» до конца срока', () =>
        expect(amountLimit(null, 38_000)).toEqual({ limit: 76_000, why: 'вдвое от «Свободно»' }));
    it('без суммы и без «Свободно» — ползунка нет, только число', () => expect(amountLimit(null, -5_000).limit).toBe(0));
});

describe('строки под ползунками', () => {
    it('влезает', () => {
        expect(amountText(once(30_000, '2026-11-26'), 30_000, END, amountLimit(30_000, 38_000)))
            .toBe('30 000 влезает: до 25 дек. останется 8 000. Больше 38 000 — уже не хватит. Ползунок — до 60 000, вдвое от суммы; точно — нажми на число.');
    });
    it('не влезает', () => {
        expect(amountText(once(45_000, '2026-11-26'), 45_000, END, amountLimit(30_000, 38_000)))
            .toBe('45 000 не влезает: 24 дек. не хватит 7 000. Влезает до 38 000 — или позже, с 26 дек.');
    });
    it('ровно на пороге — влезает, останется 0', () => {
        expect(amountText(once(38_000, '2026-11-26'), 38_000, END, amountLimit(30_000, 38_000)))
            .toBe('38 000 влезает: до 25 дек. останется 0. Больше 38 000 — уже не хватит. Ползунок — до 60 000, вдвое от суммы; точно — нажми на число.');
    });
    it('«Когда»: влезает, раньше — не хватит', () => {
        const low = rest.map((b, i) => (dates[i] < '2026-11-25' ? 30_000 : b));
        const v = decide({ dates, rest: low, unit: onceCum(dates, 1, '2026-11-26'), end: END, buffer: NZ, amount: 30_000, date: '2026-11-26', tomorrow: TOMORROW });
        expect(whenText(v, '2026-11-26', 30_000, END, TOMORROW, '2027-05-21'))
            .toBe('26 нояб. — влезает. Раньше 25 нояб. не хватит. Ползунок — до 21 мая.');
    });
    it('«Когда»: не влезает — какого дня и сколько не хватит, с какого дня влезает', () => {
        expect(whenText(once(45_000, '2026-11-26'), '2026-11-26', 45_000, END, TOMORROW, '2027-05-21'))
            .toBe('26 нояб. не влезает: 24 дек. не хватит 7 000. С 45 000 — влезает с 26 дек.');
    });
    it('«Когда» позже срока — «Свободно» в срок не меняет', () => {
        expect(whenText(once(30_000, '2027-01-10'), '2027-01-10', 30_000, END, TOMORROW, '2027-05-21'))
            .toBe('10 янв. — позже 25 дек.: «Свободно» до 25 дек. не меняет. Дальше — срок «До покупки».');
    });
    it('итог: было → станет; в минусе — когда не хватит', () => {
        expect(totalText(38_000, once(30_000, '2026-11-26'), END)).toBe('«Свободно» до 25 дек.: 38 000 → 8 000');
        expect(totalText(38_000, once(45_000, '2026-11-26'), END)).toBe('«Свободно» до 25 дек.: 38 000 → −7 000. Не хватит 24 дек.');
    });
});

describe('«Частями» и «Копить»', () => {
    it('аннуитет: 30 000, 18 %, 12 мес — 2 750 в месяц, переплата 3 005, всего 33 005', () =>
        expect(annuity(30_000, 18, 12)).toEqual({ monthly: 2750, overpay: 3005, total: 33005 }));
    it('ставка 0 — рассрочка: 2 500, без переплаты', () =>
        expect(annuity(30_000, 0, 12)).toEqual({ monthly: 2500, overpay: 0, total: 30000 }));
    it('копить n месяцев — к концу месяца последнего взноса, как бэк (SandboxLayout.stretchTargetDate)', () => {
        expect(saveDate('2026-11-20', 3)).toBe('2027-02-28');
        expect(saveDate('2026-12-31', 1)).toBe('2027-01-31');
        expect(saveDate('2027-01-15', 1)).toBe('2027-02-28');
    });
});

describe('первый платёж «Частями»', () => {
    it('через месяц, в число покупки; 31 янв. — 28 февр.; декабрь — январь', () => {
        expect(nextMonthDay('2026-11-26')).toBe('2026-12-26');
        expect(nextMonthDay('2027-01-31')).toBe('2027-02-28');
        expect(nextMonthDay('2026-12-15')).toBe('2027-01-15');
    });
});

describe('строки списка (S6-PA)', () => {
    const wish = { kind: 'WISHLIST', amount: 30_000, date: '2026-11-26', stretchMonthsDefault: 0, creditRate: null, creditTermMonths: null };
    const T = '2026-11-20';
    it('хотелка: когда и способ', () => {
        expect(sp(wishLine(wish, null, T))).toBe('26 нояб. · разом');
        expect(sp(wishLine(wish, { ref: null, amount: 35_000, date: '2027-05-31', stretchMonths: 5 }, T))).toBe('к 30 апр. · копить по 7 000 в месяц');
        expect(sp(wishLine(wish, { ref: null, amount: 30_000, date: '2026-11-26', creditRate: 18, creditTermMonths: 12 }, T)))
            .toBe('26 нояб. · частями, 12 × 2 750');
        expect(wishLine({ ...wish, date: null }, null, T)).toBe('срок не задан');
    });
    it('прошедшая дата у примеренной — о дате, не о человеке', () => {
        expect(wishLine({ ...wish, date: '2026-11-10' }, { ref: null, amount: 30_000, date: '2026-11-10' }, T)).toBe('дата прошла — примеряю на 1 дек.');
        // Сегодня покупку уже не примерить «на завтра и дальше» — как у прошедшей, переносится (мутация «<=» → «<»).
        expect(wishLine({ ...wish, date: T }, { ref: null, amount: 30_000, date: T }, T)).toBe('дата сегодня — примеряю на 1 дек.');
    });
    it('способ по умолчанию: кредит — частями, копилка и растяжка — копить, иначе — разом', () => {
        expect(defaultWay({ kind: 'CREDIT', stretchMonthsDefault: 0 }, null)).toBe('PARTS');
        expect(defaultWay({ kind: 'SAVINGS', stretchMonthsDefault: 0 }, null)).toBe('SAVE');
        expect(defaultWay({ kind: 'WISHLIST', stretchMonthsDefault: 0 }, { ref: null, amount: 1, date: '', stretchMonths: 3 })).toBe('SAVE');
        expect(defaultWay({ kind: 'WISHLIST', stretchMonthsDefault: 0 }, null)).toBe('ONCE');
    });
    it('примеренная — способ из черновика, как его читает бэк, а не из вида (ревью: «Копить» у кредита терялся)', () => {
        const p = (x: object) => ({ ref: null, amount: 1, date: '2026-12-20', ...x });
        expect(defaultWay({ kind: 'CREDIT', stretchMonthsDefault: 0 }, p({ stretchMonths: 3 }))).toBe('SAVE');
        expect(defaultWay({ kind: 'CREDIT', stretchMonthsDefault: 0 }, p({ stretchMonths: 0 }))).toBe('ONCE');
        expect(defaultWay({ kind: 'SAVINGS', stretchMonthsDefault: 5 }, p({ stretchMonths: 0 }))).toBe('ONCE');
        expect(defaultWay({ kind: 'WISHLIST', stretchMonthsDefault: 0 }, p({ creditRate: null, creditTermMonths: 12 }))).toBe('PARTS');
        expect(defaultWay({ kind: 'WISHLIST', stretchMonthsDefault: 0 }, p({ creditRate: 18, creditTermMonths: 12 }))).toBe('PARTS');
    });
    it('в запрос: «Копить» из прошлого месяца — дата от сегодня, иначе бэк ответит 400; прочее — прошедшая на 1-е', () => {
        const T = '2027-01-10';
        const t = (x: { date: string; stretchMonths: number }) => ({ ref: null, amount: 1, ...x });
        // В декабре «Копить 3» — к 31 марта; в январе 3 взноса — уже к 30 апр.
        expect(requestTry(t({ date: '2027-03-31', stretchMonths: 3 }), T).date).toBe('2027-04-30');
        // Цель дальше, чем нужно взносам, — дата та же
        expect(requestTry(t({ date: '2027-06-15', stretchMonths: 3 }), T).date).toBe('2027-06-15');
        expect(requestTry(t({ date: '2027-01-05', stretchMonths: 0 }), T).date).toBe('2027-02-01');
        expect(requestTry(t({ date: '2027-01-20', stretchMonths: 0 }), T).date).toBe('2027-01-20');
    });
    it('решённая: в плане, частями, копить', () => {
        const w = { kind: 'WISHLIST' as const, amount: 12_000, targetDate: '2026-11-30', rate: null, termMonths: null, monthlyPMT: null };
        expect(decidedLine(w, null)).toBe('в плане · 30 нояб., бронь');
        expect(sp(decidedLine(w, { purchaseType: 'CREDIT', targetAmount: 30_000, targetDate: '2026-11-26', creditRate: 18, creditTermMonths: 12 })))
            .toBe('частями, 12 × 2 750');
        expect(decidedLine(w, { purchaseType: 'SAVINGS', targetAmount: 30_000, targetDate: '2027-02-28', creditRate: null, creditTermMonths: null }))
            .toBe('копить · цель на «Целях», к 28 февр.');
        expect(sp(decidedLine({ ...w, kind: 'CREDIT', rate: 18, termMonths: 12, monthlyPMT: 2750.4 }, null))).toBe('частями, 12 × 2 750');
        expect(decidedLine({ ...w, kind: 'SAVINGS', targetDate: null }, null)).toBe('копить · без срока');
    });
});

describe('«Когда» чипами «сейчас · после зарплаты · дата» (срез 6, S6-PD; П1 спринта 9)', () => {
    const TOMORROW = '2026-12-08';
    const horizon = (h: Partial<{ type: 'NEXT_INCOME' | 'SECOND_INCOME' | 'MONTHS' | 'DATE'; endDate: string; fallback: boolean }>) =>
        ({ horizon: { type: 'NEXT_INCOME' as const, endDate: '2026-12-25', label: '', fallback: false, ...h } });

    it('«после зарплаты» — день ближайшего дохода: срок «До дохода» ответа `/pocket` без срока', () => {
        expect(paydayOf(horizon({}), TOMORROW)).toBe('2026-12-25');
        expect(paydayOf(horizon({ endDate: TOMORROW }), TOMORROW)).toBe(TOMORROW);   // доход завтра — завтра
    });
    it('дохода впереди нет — срок условный (fallback): дня зарплаты нет, а не «заведи доход» (правило 5)', () => {
        expect(paydayOf(horizon({ fallback: true, endDate: '2027-01-06' }), TOMORROW)).toBeNull();
        expect(paydayOf(horizon({ type: 'MONTHS', endDate: '2027-03-07' }), TOMORROW)).toBeNull();
        // Сервер ищет доход строго после своего «сегодня»; разошёлся день с браузером — в прошлое «Когда» не ставит.
        expect(paydayOf(horizon({ endDate: '2026-12-07' }), TOMORROW)).toBeNull();
    });
    it('чипы: с днём зарплаты — три, «после зарплаты» с датой; без него — «сейчас · дата», без упрёка (правило 12)', () => {
        expect(whenOptions('2026-12-25').map(o => o.value)).toEqual(['NOW', 'PAYDAY', 'DATE']);
        expect(sp(String(whenOptions('2026-12-25')[1].label))).toBe('после зарплаты, 25 дек.');
        expect(whenOptions('2026-12-25').map(o => o.label)).toEqual(['сейчас', expect.any(String), 'дата']);
        expect(whenOptions(null).map(o => o.value)).toEqual(['NOW', 'DATE']);
    });
    it('выбранный чип — по дате листа: ползунок и чип говорят об одном дне', () => {
        expect(whenChip('2026-12-25', TOMORROW, '2026-12-25', false)).toBe('PAYDAY');
        expect(whenChip(TOMORROW, TOMORROW, '2026-12-25', false)).toBe('NOW');
        // дата с ползунка, не совпавшая ни с одним быстрым ответом, — ни один чип не выбран
        expect(whenChip('2026-12-30', TOMORROW, '2026-12-25', false)).toBe('');
        // «Когда» пусто, пока не тронули: хотелка без срока — ни чипа, ни ручки
        expect(whenChip('', TOMORROW, '2026-12-25', false)).toBe('');
        expect(whenChip('', TOMORROW, null, false)).toBe('');
        // открыт ввод даты — выбран «дата», какой бы день ни стоял
        expect(whenChip('2026-12-25', TOMORROW, '2026-12-25', true)).toBe('DATE');
        // доход завтра: «сейчас» и «после зарплаты» — один день, выбран «после зарплаты»
        expect(whenChip(TOMORROW, TOMORROW, TOMORROW, false)).toBe('PAYDAY');
    });
});

describe('дата, набранная в поле «Когда» (ревью Gemini на #284)', () => {
    const [TOMORROW, LAST] = ['2026-12-11', '2027-06-11'];
    it('день листа — в сроке ползунка, с обеих границ; вне срока — нет', () => {
        const fits = (d: string, date = '2026-12-15') => dateFits(d, date, TOMORROW, LAST);
        expect([TOMORROW, '2027-01-15', LAST].map(d => fits(d))).toEqual([true, true, true]);
        expect(['2026-12-10', '2027-06-12', '0002-01-15', ''].map(d => fits(d))).toEqual([false, false, false, false]);
    });
    it('день, что уже стоит на листе, годится и дальше полугода: хотелка с далёким сроком не запирается', () => {
        expect(dateFits('2027-09-06', '2027-09-06', TOMORROW, LAST)).toBe(true);
        expect(dateFits('', '', TOMORROW, LAST)).toBe(true);   // пусто и было пусто — не ошибка
    });
    it('набрана целиком — год из четырёх цифр; Chrome шлёт его по цифре, «0202-01-15» — ещё не дата', () => {
        expect(['2028-03-15', '20277-03-15'].map(dateFull)).toEqual([true, true]);   // лишняя цифра — тоже набрано
        expect(['', '0002-01-15', '0020-01-15', '0202-01-15'].map(dateFull)).toEqual([false, false, false, false]);
    });
    it('пределы — с какого дня по какой, другой год назван; о сроке, не о человеке (правило 12)', () => {
        expect(sp(whenLimits('2026-12-10', TOMORROW, LAST))).toBe('с 11 дек. по 11 июн. 2027');
    });
});
