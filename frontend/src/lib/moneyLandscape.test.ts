/**
 * Горы «Денег» (П6 спринта 9; канон пейзажа, раздел 5, пп. 3, 5, 6; доски T4-1d, T5-E1…T5-E6, T5-Wd, S4-R10).
 * Проверки — по смыслу: какая сумма стала какой вершиной, где она и какой высоты; рисунок — у компонента.
 */
import { describe, expect, it } from 'vitest';
import { buildMoneyLandscape, fmtPeak, MONEY_FRAMES, moneyData, thingKind, type MoneyData, type MoneyScape } from './moneyLandscape';
import type { Account, CapitalItem, TargetFund } from '../types/api';

const acc = (over: Partial<Account>): Account => ({
    id: over.name ?? 'a', name: 'Карта', kind: 'DEBIT', trackBalance: true, purposeCategoryId: null,
    purposeCategoryName: null, creditLimit: null, availableFloor: null, isDefault: false, sortOrder: 0,
    balance: null, balanceDate: null, debt: null, allocatedThisMonth: null, floorSuggestion: null, ...over,
});
const item = (name: string, kind: 'ASSET' | 'LIABILITY', currentValue: number, isArchived = false): CapitalItem => ({
    id: name, kind, name, description: null, createdAt: '2026-05-12T00:00:00Z', currentValue,
    lastValuedAt: '2026-10-01', isArchived, rate: null, paymentRuleId: null,
});
const fund = (name: string, accountId: string | null) => ({ id: name, name, accountId } as TargetFund);

/** Данные доски T4-1d: основная 48 800, «Отпуск» 30 000 и «НЗ» 60 000, машина, долги 335 000. */
const BOARD: MoneyData = {
    main: 48_800, savings: [{ name: 'Отпуск', sum: 30_000 }, { name: 'НЗ', sum: 60_000 }],
    things: [{ item: item('Машина', 'ASSET', 850_000), kind: 'car' }],
    debts: [{ name: 'Кредитка', sum: 15_000 }, { name: 'Кредит на машину', sum: 320_000 }], debtTotal: 335_000,
};
const EMPTY: MoneyData = { main: 0, savings: [], things: [], debts: [], debtTotal: 0 };

const label = (m: MoneyScape, name: string) => m.peaks.find(p => p.name === name)!;
/** Верх вершины — по началу пунктира: подпись могла встать выше, чтобы не налезть на соседнюю. */
const topOf = (m: MoneyScape, name: string) => label(m, name).lead[1] + 3;
const heightOf = (m: MoneyScape, size: 'narrow' | 'wide', name: string, layer: 'far' | 'mid') => {
    return MONEY_FRAMES[size][layer](label(m, name).x) - topOf(m, name);
};
const noNaN = (m: MoneyScape) => expect(JSON.stringify(m)).not.toMatch(/NaN|undefined|Infinity/);

describe('что из «Денег» становится горой', () => {
    const main = acc({ name: 'Основная карта', isDefault: true, balance: 48_800 });
    const together = acc({ name: 'Вторая', kind: 'DEBIT', trackBalance: true, balance: 1_200 });
    const credit = acc({ name: 'Кредитка', kind: 'CREDIT', balance: 85_000, creditLimit: 100_000, debt: 15_000 });
    const paidCredit = acc({ name: 'Закрытая кредитка', kind: 'CREDIT', balance: 50_000, creditLimit: 50_000, debt: 0 });
    const petrol = acc({ name: 'Бензин', kind: 'DEBIT', trackBalance: false, balance: 7_000, allocatedThisMonth: 5_000 });
    const saving = acc({ name: 'Накопительный счёт', kind: 'DEPOSIT', balance: 30_000 });
    const deposit = acc({ name: 'Вклад', kind: 'DEPOSIT', balance: 60_000 });
    const emptyDeposit = acc({ name: 'Пустой вклад', kind: 'DEPOSIT', balance: 0 });
    const d = moneyData([main, together, credit, paidCredit, petrol, saving, deposit, emptyDeposit],
        [fund('Отпуск', saving.id), fund('НЗ', deposit.id), fund('Ремонт', deposit.id), fund('Подарки', null)],
        { liabilitiesTotal: 340_000, items: [item('Машина', 'ASSET', 850_000), item('Кредит на машину', 'LIABILITY', 320_000),
            item('Дача', 'ASSET', 1_000_000, true), item('Старый долг', 'LIABILITY', 5_000, true)] });

    it('основная — одна вершина с картой «на всё»: «считается вместе с основной»; кредитка и карта для трат — не в ней', () => {
        expect(d.main).toBe(50_000);
    });
    it('накопительная с деньгами — вершина; одна копилка на счёте — её имя, иначе имя счёта; пустой — без вершины', () => {
        expect(d.savings).toEqual([{ name: 'Отпуск', sum: 30_000 }, { name: 'Вклад', sum: 60_000 }]);
    });
    it('долги — кредитки с долгом и живые долги; одна сумма — как «должен»', () => {
        expect(d.debts.map(p => [p.name, p.sum])).toEqual([['Кредитка', 15_000], ['Кредит на машину', 320_000]]);
        expect(d.debts[0].account).toBe(credit);
        expect(d.debts[1].item?.name).toBe('Кредит на машину');
        expect(d.debtTotal).toBe(340_000);   // «должен» под капиталом, а не сумма строк
        expect(moneyData([], [], { items: [], liabilitiesTotal: -10 }).debtTotal).toBe(0);
    });
    it('вещи — живое имущество; проданное — в «Архивных», не на лугу', () => {
        expect(d.things.map(t => [t.item.name, t.kind])).toEqual([['Машина', 'car']]);
    });
    it('силуэт по имени: дом, машина, остальное — сундуком', () => {
        expect(['Квартира', 'Дача', 'Дом в деревне', 'Машина', 'Автомобиль', 'Всё остальное', 'Картина'].map(thingKind))
            .toEqual(['house', 'house', 'house', 'car', 'car', 'chest', 'chest']);
        // По первому слову: чужое слово в середине силуэта не меняет.
        expect(['Стиральная машина', 'Автокресло', 'Домашний кинотеатр'].map(thingKind)).toEqual(['chest', 'chest', 'chest']);
    });
});

describe('сумма у горы', () => {
    it('до миллиона — как в списке, без округления вверх', () => {
        expect(fmtPeak(48_800).replace(/\s/g, ' ')).toBe('48 800');
        expect(fmtPeak(99_999.99).replace(/\s/g, ' ')).toBe('99 999,99');
    });
    it('от миллиона — «3,2 млн», тоже вниз', () => {
        expect(fmtPeak(3_200_000)).toBe('3,2 млн');
        expect(fmtPeak(8_550_000)).toBe('8,5 млн');
        expect(fmtPeak(1_000_000)).toBe('1 млн');
    });
});

describe.each(['narrow', 'wide'] as const)('горы, %s', size => {
    const f = MONEY_FRAMES[size];
    const m = buildMoneyLandscape(BOARD, size);

    it('рамка — 390 × 360 и 1440 × 300 и 14 под скруглением листа', () => {
        expect([m.w, m.h]).toEqual(size === 'narrow' ? [390, 360] : [1440, 314]);
        noNaN(m);
    });
    it('основная — вершиной среднего слоя, накопительные — дальнего', () => {
        expect(label(m, 'Основная').x).toBe(f.mainX);
        expect(m.peaks.map(p => p.name)).toEqual(['Основная', 'НЗ', 'Отпуск']);
    });
    it('высота — корнем от самой большой суммы: самая большая во всю высоту слоя, вчетверо меньшая — вдвое ниже', () => {
        expect(heightOf(m, size, 'НЗ', 'far')).toBeCloseTo(f.maxH, 0);
        const q = buildMoneyLandscape({ ...BOARD, main: 15_000 }, size);
        expect(heightOf(q, size, 'Основная', 'mid')).toBeCloseTo(f.maxH / 2, 0);
    });
    it('самая большая накопительная — правее центра, остальные не по убыванию', () => {
        expect(label(m, 'НЗ').x).toBeGreaterThan(m.w / 2);
        expect(label(m, 'Отпуск').x).toBeLessThan(label(m, 'НЗ').x);
    });
    it('посёлок — одна сумма; одна вещь — её имя', () => {
        expect([m.village!.name, m.village!.sum.replace(/\s/g, ' ')]).toEqual(['Машина', '850 000']);
        expect(m.things.map(t => t.kind)).toEqual(['car']);
        expect(m.road).not.toBeNull();
    });
    it('долги — дальний хребет одной суммой; из чего — строками по нажатию, от большего', () => {
        expect(m.debtRidge).not.toBeNull();
        expect([m.debts!.name, m.debts!.sum.replace(/\s/g, ' ')]).toEqual(['Долги', '335 000']);
        expect(m.debts!.lines.map(l => l.name)).toEqual(['Кредит на машину', 'Кредитка']);
    });
    it('подписи на местах досок, пока не сходятся: основная выше долгов, как на T4-1d', () => {
        expect(m.debts!.y).toBe(f.debtLabel.y);
        expect(label(m, 'Основная').y).toBeLessThan(m.debts!.y);
    });
    it.each([
        ['основная на высоте подписи долгов', { ...BOARD, main: 24_500 }],
        ['четыре накопительные с длинными именами одной высоты', { ...BOARD, savings: ['Накопительный счёт', 'Вклад до весны', 'Подушка в Сбере', 'На машину', 'Отпуск'].map(name => ({ name, sum: 60_000 })) }],
        ['две длинные рядом', { ...BOARD, savings: [{ name: 'Накопительный счёт', sum: 60_000 }, { name: 'Вклад до весны 2027', sum: 50_000 }] }],
    ])('подписи не налезают друг на друга: %s', (_, data) => {
        const e = buildMoneyLandscape(data as MoneyData, size);
        const all = [...e.peaks, e.village!, e.debts!];
        const box = (l: typeof all[number]) => {
            const w = Math.max(l.name.length * 6.2, l.sum.length * 7.6);
            return l.anchor === 'middle' ? [l.x - w / 2, l.x + w / 2] : [l.x, l.x + w];
        };
        for (const a of all) for (const b of all) {
            if (a === b) continue;
            const [a0, a1] = box(a), [b0, b1] = box(b);
            expect(Math.abs(a.y - b.y) >= 30 || a1 <= b0 || b1 <= a0, `${a.name} и ${b.name}`).toBe(true);
        }
        for (const l of all) expect(l.lead[3]).toBe(l.y + 18);   // пунктир — от подписи до своей вершины
    });
    it('зона нажатия долгов не накрывает подпись основной', () => {
        for (const main of [24_500, 30_000, 48_800, 60_000]) {
            const e = buildMoneyLandscape({ ...BOARD, main }, size);
            const h = e.debts!.hit, o = label(e, 'Основная');
            const w = Math.max(o.name.length * 6.2, o.sum.length * 7.6);
            const apart = h.x + h.w <= o.x - w / 2 || o.x + w / 2 <= h.x || h.y + h.h <= o.y - 11 || o.y + 18 <= h.y;
            expect(apart, `основная ${main}`).toBe(true);
        }
    });
    it('строки «из чего» не заходят под «Свободно до …»: не влезли вверх — идут вниз от имени', () => {
        const debts = ['Ипотека', 'Кредитка', 'Рассрочка', 'Автокредит', 'Займ у брата', 'Сплит'].map((name, i) => ({ name, sum: 100_000 * (i + 1) }));
        const e = buildMoneyLandscape({ ...BOARD, main: 24_500, debts, debtTotal: 2_100_000 }, size);
        expect(e.debts!.lineY).toHaveLength(5);
        expect(Math.min(...e.debts!.lineY) - 11).toBeGreaterThanOrEqual(f.textTop);
        expect(e.debts!.lineY).toEqual([...e.debts!.lineY].sort((a, b) => a - b));
        // Влезли — нижняя строка на месте суммы, остальные над ней.
        const v = buildMoneyLandscape(BOARD, size).village!;
        expect(v.lineY.at(-1)).toBe(v.y + 14);
    });
    it('основная в минусе — подпись у подножия без вершины; ноль — без подписи', () => {
        const neg = buildMoneyLandscape({ ...BOARD, main: -3_000 }, size);
        expect(label(neg, 'Основная').sum.replace(/\s/g, ' ')).toBe('−3 000');
        expect(heightOf(neg, size, 'Основная', 'mid')).toBeCloseTo(0, 0);
        expect(neg.aria.replace(/\s/g, ' ')).toContain('основная −3 000 ₽');
        expect(buildMoneyLandscape({ ...BOARD, main: 0 }, size).peaks.map(p => p.name)).not.toContain('Основная');
    });
    it('зона нажатия посёлка больше рисунка', () => {
        expect(m.village!.hit.w).toBeGreaterThanOrEqual(44);
        expect(m.village!.hit.h).toBeGreaterThanOrEqual(44);
        expect(m.debts!.hit.h).toBeGreaterThanOrEqual(44);
    });

    // Крайние случаи — канон, раздел 5, п. 6: подписей ровно столько, сколько вещей в шапке.
    it('T5-E1, только основная: одна вершина, холм с лесом, луг — без посёлка, дороги и хребта долгов', () => {
        const e = buildMoneyLandscape({ ...EMPTY, main: 48_800 }, size);
        expect(e.peaks.map(p => p.name)).toEqual(['Основная']);
        expect([e.village, e.debts, e.debtRidge, e.road]).toEqual([null, null, null, null]);
        expect(e.things).toEqual([]);
        expect(e.hillFirs).not.toBe('');
        expect(e.villageFirs).not.toBe('');
        expect(heightOf(e, size, 'Основная', 'mid')).toBeCloseTo(f.maxH, 0);
        noNaN(e);
    });
    it('T5-E2, больше трёх накопительных: три самые большие подписаны, остальные — одной вершиной «ещё N» их суммой', () => {
        const savings = [['Ремонт', 45_000], ['НЗ', 60_000], ['Отпуск', 30_000], ['Подарки', 20_000], ['Машина', 10_000],
            ['Учёба', 10_000], ['Отдых', 5_000]].map(([name, sum]) => ({ name: name as string, sum: sum as number }));
        const e = buildMoneyLandscape({ ...BOARD, savings }, size);
        expect(e.peaks.map(p => p.name)).toEqual(['Основная', 'НЗ', 'Ремонт', 'Отпуск', 'ещё 4']);
        expect(label(e, 'ещё 4').sum.replace(/\s/g, ' ')).toBe('45 000');
        expect(label(e, 'ещё 4').x).toBe(f.moreX);
    });
    it('T5-E4, очень разные суммы: основная остаётся вершиной, порядок высот — как у сумм', () => {
        const e = buildMoneyLandscape({ ...BOARD, savings: [{ name: 'НЗ', sum: 400_000 }, { name: 'На квартиру', sum: 3_200_000 }] }, size);
        expect(heightOf(e, size, 'На квартиру', 'far')).toBeCloseTo(f.maxH, 0);
        const mainH = heightOf(e, size, 'Основная', 'mid');
        expect(mainH).toBeGreaterThan(10);   // прямо от денег — 1,8 px: «основная тает» (T5-E3, не взято)
        expect(mainH).toBeLessThan(heightOf(e, size, 'НЗ', 'far'));
        expect(label(e, 'На квартиру').sum).toBe('3,2 млн');
    });
    it('T5-E5, нет имущества: нет посёлка и дороги, ёлки на лугу остаются', () => {
        const e = buildMoneyLandscape({ ...BOARD, things: [] }, size);
        expect([e.village, e.road]).toEqual([null, null]);
        expect(e.villageFirs).not.toBe('');
        expect(e.debts).not.toBeNull();
    });
    it('T5-E6, нет долгов: нет хребта и подписи', () => {
        const e = buildMoneyLandscape({ ...BOARD, debts: [], debtTotal: 0 }, size);
        expect([e.debtRidge, e.debts]).toEqual([null, null]);
    });
    it('одни долги: ни вершин, ни посёлка — хребет долгов на пустых горах', () => {
        const e = buildMoneyLandscape({ ...EMPTY, debts: [{ name: 'Ипотека', sum: 2_900_000 }], debtTotal: 2_900_000 }, size);
        expect(e.peaks).toEqual([]);
        expect(e.debts!.sum).toBe('2,9 млн');
        noNaN(e);
    });
    it('одна накопительная — правее центра', () => {
        const e = buildMoneyLandscape({ ...BOARD, savings: [{ name: 'НЗ', sum: 60_000 }] }, size);
        expect(label(e, 'НЗ').x).toBeGreaterThan(e.w / 2);
    });
    it('всё по нулям — пустые горы без единой подписи', () => {
        const e = buildMoneyLandscape(EMPTY, size);
        expect([e.peaks, e.village, e.debts]).toEqual([[], null, null]);
        noNaN(e);
    });
    it('несколько вещей — «Имущество» общей суммой; на лугу не больше четырёх силуэтов, строки — у всех', () => {
        const things = ['Квартира', 'Машина', 'Гараж', 'Картина', 'Лодка', 'Мотоцикл'].map((n, i) =>
            ({ item: item(n, 'ASSET', 100_000 * (i + 1)), kind: thingKind(n) }));
        const e = buildMoneyLandscape({ ...BOARD, things }, size);
        expect([e.village!.name, e.village!.sum]).toEqual(['Имущество', '2,1 млн']);
        expect(e.things).toHaveLength(4);
        expect(e.things[0].window).not.toBeNull();   // дом первым, тёплое — его окно
        expect(e.village!.lines.map(l => l.name)).toEqual(['Мотоцикл', 'Лодка', 'Картина', 'Гараж', 'ещё 2']);
        expect(e.village!.lines[0].item?.name).toBe('Мотоцикл');
        expect(e.village!.lines[4].item).toBeUndefined();
    });
});

it('описание для чтения с экрана — всё, что на горах, точными суммами', () => {
    expect(buildMoneyLandscape(BOARD, 'narrow').aria.replace(/\s/g, ' ')).toBe('Горы денег: основная 48 800 ₽; '
        + 'накопительные — вершина на карту: Отпуск 30 000 ₽, НЗ 60 000 ₽; карты для трат — холм с лесом; '
        + 'у дороги имущество: Машина 850 000 ₽; долги 335 000 ₽ — дальний хребет на горизонте');
});
