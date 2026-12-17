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
/** Верх вершины — от строки имени: подпись на 30 выше верха (над точкой — пунктир). */
const topOf = (m: MoneyScape, name: string) => label(m, name).y + 30;
const heightOf = (m: MoneyScape, size: 'narrow' | 'wide', name: string, layer: 'far' | 'mid') => {
    const l = label(m, name);
    return MONEY_FRAMES[size][layer](l.x) - (l.y + 30);
};
const noNaN = (m: MoneyScape) => expect(JSON.stringify(m)).not.toMatch(/NaN|undefined|Infinity/);

describe('что из «Денег» становится горой', () => {
    const main = acc({ name: 'Основная карта', isDefault: true, balance: 48_800 });
    const together = acc({ name: 'Вторая', kind: 'DEBIT', trackBalance: true, balance: 1_200 });
    const credit = acc({ name: 'Кредитка', kind: 'CREDIT', balance: 85_000, creditLimit: 100_000, debt: 15_000 });
    const paidCredit = acc({ name: 'Закрытая кредитка', kind: 'CREDIT', balance: 50_000, creditLimit: 50_000, debt: 0 });
    const petrol = acc({ name: 'Бензин', kind: 'DEBIT', trackBalance: false, allocatedThisMonth: 5_000 });
    const saving = acc({ name: 'Накопительный счёт', kind: 'DEPOSIT', balance: 30_000 });
    const deposit = acc({ name: 'Вклад', kind: 'DEPOSIT', balance: 60_000 });
    const emptyDeposit = acc({ name: 'Пустой вклад', kind: 'DEPOSIT', balance: 0 });
    const d = moneyData([main, together, credit, paidCredit, petrol, saving, deposit, emptyDeposit],
        [fund('Отпуск', saving.id), fund('НЗ', deposit.id), fund('Ремонт', deposit.id), fund('Подарки', null)],
        { liabilitiesTotal: 335_000, items: [item('Машина', 'ASSET', 850_000), item('Кредит на машину', 'LIABILITY', 320_000),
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
        expect(d.debtTotal).toBe(335_000);
    });
    it('вещи — живое имущество; проданное — в «Архивных», не на лугу', () => {
        expect(d.things.map(t => [t.item.name, t.kind])).toEqual([['Машина', 'car']]);
    });
    it('силуэт по имени: дом, машина, остальное — сундуком', () => {
        expect(['Квартира', 'Дача', 'Машина', 'Автомобиль', 'Всё остальное', 'Картина'].map(thingKind))
            .toEqual(['house', 'house', 'car', 'car', 'chest', 'chest']);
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
    it('подпись долгов не налезает на подпись основной: сошлись по высоте — долги выше, пунктир до хребта', () => {
        expect(m.debts!.y).toBe(f.debtLabel.y);   // основная 48 800 — подпись выше подписи долгов, как на T4-1d
        const e = buildMoneyLandscape({ ...BOARD, main: 24_500 }, size);
        const mainY = label(e, 'Основная').y;
        if (size === 'narrow') {
            expect(Math.abs(mainY - f.debtLabel.y)).toBeLessThan(30);
            expect(e.debts!.y).toBe(mainY - 32);
            expect(e.debts!.lead[1]).toBe(f.debtLabel.lead[1]);
            expect(e.debts!.lead[3]).toBe(e.debts!.y + 18);
        } else {
            expect(e.debts!.y).toBe(f.debtLabel.y);   // на 1440 основная далеко справа от подписи долгов
        }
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
