/**
 * Горы «Денег» языком Ж — шапка над списком (решение 64; канон 2026-11-19-landscape-language.md, раздел 5; доски T4-1d,
 * T5-E1…T5-E6, T5-Wd, T3-P2; посёлок по нажатию — S4-R10). Список под шапкой не меняется.
 *
 * Слои от дальнего: хребет долгов одной суммой (Д2); накопительные — вершина на карту; основная — средний слой; холм с лесом —
 * карты для трат, высота постоянная, суммы нет; луг — вещи у дороги посёлком с одной суммой. Высота вершины — корень из доли
 * от самой большой суммы на экране, самая большая — во всю высоту слоя: «примерно», без шкалы (правило 3).
 *
 * Чистые функции: компонент только рисует то, что здесь посчитано.
 */
import type { Account, CapitalItem, CapitalSummary, TargetFund } from '../types/api';
import { fmtAmount, fmtNum } from './format';

export type MoneySize = 'narrow' | 'wide';
type Pt = [number, number];
/** Ёлка: x, высота, ширина. */
type Fir = [number, number, number];

/**
 * Цвета слоёв — те же переменные, что `LAND_COLORS` в lib/landscape.ts (П5): после вливания П5 — импорт оттуда.
 * Значения — в ds/tokens.css, днём и ночью.
 */
const LAND = {
    far: 'var(--sf-land-far)', farAir: 'var(--sf-land-far-air)',
    mid: 'var(--sf-land-mid)', midAir: 'var(--sf-land-mid-air)',
    near: 'var(--sf-land-near)', nearAir: 'var(--sf-land-near-air)',
} as const;

/** Слой с дымкой у низа — как `ArtLayer` в lib/landscape.ts (П5). */
export interface MoneyLayer {
    points: string; fill: string;
    haze: { y0: number; y1: number; air: string; opacity: number };
}

const r1 = (n: number) => Math.round(n * 10) / 10;
const g = (x: number, c: number, w: number) => Math.exp(-(((x - c) / w) ** 2));
/** Псевдослучай от номера: вершины и ёлки одинаковы при каждом показе. */
const rnd = (i: number, k: number) => { const s = Math.sin(i * 127.1 + k * 311.7) * 43758.5453; return s - Math.floor(s); };

// ---------- Данные: что из «Денег» становится горой ----------

export type ThingKind = 'house' | 'car' | 'chest';

export interface DebtPart {
    name: string; sum: number;
    /** Что открыть по нажатию: лист кредитки или лист долга. */
    account?: Account; item?: CapitalItem;
}

export interface MoneyData {
    /** Основная и вторая карта «на всё» — одна вершина: «считается вместе с основной» (п. 10 спеки среза 4). */
    main: number;
    /** Накопительные с деньгами — вершина на карту. */
    savings: { name: string; sum: number }[];
    things: { item: CapitalItem; kind: ThingKind }[];
    debts: DebtPart[];
    /** «должен» под капиталом — та же сумма. */
    debtTotal: number;
}

/** Вид вещи по имени — только силуэт на лугу: дом, машина, остальное — сундуком (доска T3-P2). */
export function thingKind(name: string): ThingKind {
    // По первому слову: «Стиральная машина» — не машина, «Домашний кинотеатр» — не дом (ревью П6).
    const w = name.trim().toLowerCase().split(/\s+/)[0] ?? '';
    if (/^(машин|автомоб|авто$|мото|байк|скутер|лодк|катер)/.test(w)) return 'car';
    if (/^(кварт|дом$|дач|комнат|участ|гараж|студи|недвиж)/.test(w)) return 'house';
    return 'chest';
}

export function moneyData(accounts: Account[], funds: TargetFund[], summary: Pick<CapitalSummary, 'items' | 'liabilitiesTotal'>): MoneyData {
    const live = summary.items.filter(i => !i.isArchived && i.currentValue > 0);
    const main = accounts
        .filter(a => a.isDefault || ((a.kind === 'DEBIT' || a.kind === 'CASH') && a.trackBalance))
        .reduce((s, a) => s + (a.balance ?? 0), 0);
    const savings = accounts.filter(a => a.kind === 'DEPOSIT' && !a.isDefault && (a.balance ?? 0) > 0).map(a => {
        // Одна копилка на счёте — её имя, как на досках («НЗ», «Отпуск»); несколько или ни одной — имя счёта.
        const own = funds.filter(f => f.accountId === a.id);
        return { name: own.length === 1 ? own[0].name : a.name, sum: a.balance! };
    });
    const debts: DebtPart[] = [
        ...accounts.filter(a => a.kind === 'CREDIT' && (a.debt ?? 0) > 0).map(a => ({ name: a.name, sum: a.debt!, account: a })),
        ...live.filter(i => i.kind === 'LIABILITY').map(i => ({ name: i.name, sum: i.currentValue, item: i })),
    ];
    return {
        main, savings, debts, debtTotal: Math.max(0, summary.liabilitiesTotal),
        things: live.filter(i => i.kind === 'ASSET').map(item => ({ item, kind: thingKind(item.name) })),
    };
}

/** Сумма у горы: до миллиона — как в списке, без округления вверх; дальше — «3,2 млн», тоже вниз (п. 8 спеки среза 4). */
export function fmtPeak(v: number): string {
    if (v < 1_000_000) return fmtNum(v);
    return `${(Math.floor(v / 100_000) / 10).toLocaleString('ru-RU')} млн`;
}

// ---------- Геометрия ----------

interface MoneyFrame {
    w: number; h: number;
    /** Высота самой большой вершины — во всю высоту слоя. */
    maxH: number;
    far: (x: number) => number; mid: (x: number) => number; near: (x: number) => number; meadow: (x: number) => number;
    mainX: number;
    /** Места накопительных по месту в ряду сумм: самая большая правее центра, остальные неровно с двух сторон (решение 63). */
    slots: number[][]; moreX: number;
    /** x последней вещи посёлка; без вещей ёлки луга стоят там же. */
    thingsEnd: number;
    road: (vx: number, vy: number) => string;
    villageFirs: (vx: number) => Fir[];
    hillFirs: Fir[];
    debtRidge: { base: (x: number) => number; peaks: [number, number, number, number][] };
    /** Подпись хребта долгов: имя, под ним сумма; пунктир вниз к хребту. */
    debtLabel: { x: number; y: number; lead: [number, number, number, number] };
    sun: { x: number; y: number; r: number };
    haze: Record<'far' | 'mid' | 'near', [number, number, number]>;
    /** Выше — «Свободно до …» и профиль поверх гор: поднятая подпись и строки «из чего» сюда не заходят. */
    textTop: number;
}

const baseFirs = (vx: number): Fir[] => [[vx - 34, 15, 5.5], [vx - 27, 21, 6.5], [vx + 30, 17, 6], [vx + 37, 12, 5], [vx - 46, 11, 4.5]];

/**
 * 390 × 360 — шапка T4-1d и T5-E*; 1440 — T5-Wd, 300 и ещё 14 под скруглением листа: на доске лист кончается у луга, а здесь
 * заходит на небо на 14 px (как на 390), и без них луг с посёлком ушёл бы под лист.
 */
export const MONEY_FRAMES: Record<MoneySize, MoneyFrame> = {
    narrow: {
        w: 390, h: 360, maxH: 118,
        far: x => 222 - 8 * g(x, 40, 70) + 4 * g(x, 360, 50),
        mid: x => 256 - 6 * g(x, 230, 90),
        near: x => 296 - 30 * g(x, 330, 62) - 4 * g(x, 140, 70),
        meadow: x => 314 - 5 * g(x, 120, 80) + 3 * g(x, 330, 60),
        mainX: 92, slots: [[268], [268, 186], [268, 160, 336]], moreX: 214, thingsEnd: 150,
        road: (vx, vy) => `M188,360 Q172,${r1(vy + 22)} ${r1(vx + 2)},${r1(vy - 0.5)} L${r1(vx + 7)},${r1(vy - 0.5)} Q196,${r1(vy + 20)} 232,360 Z`,
        villageFirs: baseFirs,
        hillFirs: Array.from({ length: 13 }, (_, i): Fir => [262 + i * 10 + 4 * rnd(i, 5), 14 + 16 * rnd(i, 6), 6 + 3 * rnd(i, 7)]),
        debtRidge: { base: x => 205 + 3 * Math.sin(x / 23), peaks: [[30, 26, 206, 21], [146, 18, 206, 22], [226, 14, 207, 23], [372, 30, 206, 24]] },
        debtLabel: { x: 20, y: 150, lead: [30, 177, 30, 168] },
        sun: { x: 318, y: 132, r: 20 },
        haze: { far: [120, 226, 0.95], mid: [190, 262, 0.85], near: [270, 300, 0.3] },
        textTop: 64,
    },
    wide: {
        w: 1440, h: 314, maxH: 118,
        far: x => 196 - 6 * g(x, 160, 160) + 5 * g(x, 1340, 140),
        mid: x => 232 - 6 * g(x, 520, 260),
        near: x => 268 - 34 * g(x, 1230, 150) - 5 * g(x, 330, 180),
        meadow: x => 284 - 5 * g(x, 600, 220) + 3 * g(x, 1240, 160),
        mainX: 430, slots: [[1000], [1000, 720], [1000, 700, 1250]], moreX: 860, thingsEnd: 640,
        road: (vx, vy) => `M596,314 Q584,${r1(vy + 14)} ${r1(vx + 2)},${r1(vy - 0.5)} L${r1(vx + 7)},${r1(vy - 0.5)} Q610,${r1(vy + 12)} 656,314 Z`,
        villageFirs: vx => [...baseFirs(vx), [vx + 120, 13, 5], [vx + 128, 18, 6]],
        hillFirs: Array.from({ length: 30 }, (_, i): Fir => [1060 + i * 12 + 5 * rnd(i, 5), 14 + 18 * rnd(i, 6), 6 + 3 * rnd(i, 7)]),
        debtRidge: { base: x => 172 + 3 * Math.sin(x / 23), peaks: [[150, 26, 173, 21], [520, 18, 173, 22], [860, 16, 174, 23], [1330, 30, 173, 24]] },
        debtLabel: { x: 140, y: 117, lead: [150, 144, 150, 135] },
        sun: { x: 1180, y: 150, r: 22 },
        haze: { far: [96, 200, 0.95], mid: [160, 238, 0.85], near: [236, 272, 0.3] },
        textTop: 64,
    },
};

/** Вершина: острая, несимметричная, с плечом на одном склоне (П3, П5); мягкая — у основной. */
export function peak(x: number, h: number, b: number, seed: number, soft = false, k = 1): Pt[] {
    const wl = k * h * (0.85 + 0.45 * rnd(seed, 1)), wr = k * h * (1.05 + 0.5 * rnd(seed, 2));
    const L: Pt[] = soft ? [[x - wl, b], [x - 0.45 * wl, b - 0.55 * h]] : [[x - wl, b], [x - 0.52 * wl, b - 0.48 * h], [x - 0.4 * wl, b - 0.5 * h]];
    const R: Pt[] = soft ? [[x + 0.4 * wr, b - 0.6 * h], [x + wr, b]] : [[x + 0.24 * wr, b - 0.74 * h], [x + 0.33 * wr, b - 0.72 * h], [x + wr, b]];
    return [...L, [x, b - h], ...R];
}

const at = (pl: Pt[], x: number) => {
    for (let i = 1; i < pl.length; i++) {
        const [a, c] = [pl[i - 1], pl[i]];
        if (x >= a[0] && x <= c[0]) return a[1] + (c[1] - a[1]) * (x - a[0]) / (c[0] - a[0] || 1);
    }
    return Infinity;
};

/** Хребет: основа и вершины поверх неё — по каждой x берётся самая высокая точка. */
function ridge(base: (x: number) => number, peaks: Pt[][], w: number): Pt[] {
    const xs = new Set<number>();
    for (let x = 0; x <= w; x += 2) xs.add(x);
    for (const [x] of peaks.flat()) if (x >= 0 && x <= w) xs.add(r1(x));
    return [...xs].sort((a, b) => a - b).map((x): Pt => [x, Math.min(base(x), ...peaks.map(pl => at(pl, x)))]);
}

const sample = (f: (x: number) => number, w: number): Pt[] => Array.from({ length: w / 5 + 1 }, (_, i): Pt => [i * 5, f(i * 5)]);

/** Многоугольник слоя до низа рамки. */
const area = (pts: Pt[], h: number) =>
    [[pts[0][0], h], ...pts, [pts[pts.length - 1][0], h]].map(([x, y]) => `${r1(x)},${r1(y)}`).join(' ');

const spikes = (list: Fir[], base: (x: number) => number) => list.map(([x, h, w]) =>
    `M${r1(x - w / 2)},${r1(base(x) + 2)} L${r1(x)},${r1(base(x) - h)} L${r1(x + w / 2)},${r1(base(x) + 2)} Z`).join(' ');

/** Вещи — силуэтом в тоне луга; тёплое только окно дома (П6, решения 62–64). */
function thingShape(kind: ThingKind, x: number, y: number): { d: string; window: { x: number; y: number; w: number; h: number } | null } {
    if (kind === 'car') {
        const d = `M${r1(x - 11)},${r1(y - 1.5)} L${r1(x - 11)},${r1(y - 4.5)} Q${r1(x - 11)},${r1(y - 5.6)} ${r1(x - 9)},${r1(y - 5.9)}`
            + ` L${r1(x - 5.5)},${r1(y - 6.3)} L${r1(x - 2.6)},${r1(y - 9.8)} L${r1(x + 4)},${r1(y - 9.8)} L${r1(x + 7)},${r1(y - 6.3)}`
            + ` L${r1(x + 9.6)},${r1(y - 5.6)} Q${r1(x + 11)},${r1(y - 5.2)} ${r1(x + 11)},${r1(y - 3.6)} L${r1(x + 11)},${r1(y - 1.5)} Z`
            + wheel(x - 6, y - 1.8) + wheel(x + 6, y - 1.8);
        return { d, window: null };
    }
    if (kind === 'house') {
        const d = `M${r1(x - 8)},${r1(y)} L${r1(x - 8)},${r1(y - 9)} L${r1(x)},${r1(y - 17)} L${r1(x + 8)},${r1(y - 9)} L${r1(x + 8)},${r1(y)} Z`
            + ` M${r1(x + 3.5)},${r1(y - 13)} L${r1(x + 3.5)},${r1(y - 18)} L${r1(x + 6)},${r1(y - 18)} L${r1(x + 6)},${r1(y - 10.5)} Z`;
        return { d, window: { x: r1(x - 4.5), y: r1(y - 7.5), w: 3.2, h: 3.2 } };
    }
    return { d: `M${r1(x - 6.5)},${r1(y)} L${r1(x - 6.5)},${r1(y - 6.5)} Q${r1(x)},${r1(y - 11)} ${r1(x + 6.5)},${r1(y - 6.5)} L${r1(x + 6.5)},${r1(y)} Z`, window: null };
}
const wheel = (cx: number, cy: number) => ` M${r1(cx - 2.4)},${r1(cy)} a2.4,2.4 0 1,0 4.8,0 a2.4,2.4 0 1,0 -4.8,0 Z`;

// ---------- Модель ----------

/** Подпись: имя, под ним сумма; пунктир от подписи к месту. y — строка имени. */
export interface MoneyLabel {
    x: number; y: number; anchor: 'start' | 'middle';
    lead: [number, number, number, number];
    name: string; sum: string;
}
export interface MoneyLine { name: string; sum: string; account?: Account; item?: CapitalItem }
/** Подпись, которая по нажатию раскрывается строками «из чего» (решение 62, доска S4-R10). */
export interface MoneyGroup extends MoneyLabel {
    lines: MoneyLine[];
    /** Строка текста каждой строки «из чего»: снизу вверх на месте суммы, а не влезли под «Свободно» — вниз от имени. */
    lineY: number[];
    /** Зона нажатия больше рисунка: вещь на лугу мелкая (канон, раздел 4б). */
    hit: { x: number; y: number; w: number; h: number };
}

export interface MoneyScape {
    w: number; h: number;
    sun: { x: number; y: number; r: number };
    /** Хребет долгов; null — долгов нет, хребта нет. */
    debtRidge: string | null;
    /** Дальний — накопительные, средний — основная, ближний холм — карты для трат. */
    layers: MoneyLayer[];
    hillFirs: string;
    meadow: string;
    /** Дорога к посёлку; нет имущества — нет дороги. */
    road: string | null;
    villageFirs: string;
    things: { kind: ThingKind; d: string; window: { x: number; y: number; w: number; h: number } | null }[];
    /** Основная и накопительные — подпись у каждой вершины; «ещё N» — одна на остальные. */
    peaks: MoneyLabel[];
    village: MoneyGroup | null;
    debts: MoneyGroup | null;
    /** Описание для чтения с экрана. */
    aria: string;
}

/** Подписано три самые большие накопительные, остальные — одной вершиной «ещё N» (решение 64). */
const SIGNED = 3;
/** Вещей на лугу рисуется не больше — посёлок, а не город; сумма и строки — у всех. */
const DRAWN_THINGS = 4;
/** Строк «из чего» не больше; остальное — строкой «ещё N». */
const LINES = 5;
/** Имя у горы — коротко: длинное налезало бы на соседнюю вершину. */
const short = (s: string, n = 14) => (s.length > n ? `${s.slice(0, n - 1).trimEnd()}…` : s);

/** Ширина подписи на глаз: имя кеглем 11, сумма 12,5, жирнее. */
const labelW = (name: string, sum: string) => Math.max(name.length * 6.2, sum.length * 7.6);
/** Строка «из чего»: имя и сумма кеглем 12. */
export const lineW = (l: MoneyLine) => (l.name.length + l.sum.length + 1) * 6.8;
/** Шаг строк «из чего». */
export const LINE_STEP = 15;

/** Подпись по горизонтали, с полем 4 с каждой стороны. */
const spanX = (l: MoneyLabel): [number, number] => {
    const w = labelW(l.name, l.sum) + 8;
    return l.anchor === 'middle' ? [l.x - w / 2, l.x + w / 2] : [l.x - 4, l.x + w - 4];
};

const clash = (a: MoneyLabel, b: MoneyLabel) => {
    const [a0, a1] = spanX(a), [b0, b1] = spanX(b);
    return Math.abs(a.y - b.y) < 30 && a1 > b0 && b1 > a0;
};

/** Поднять некуда — имя короче: длиннее из двух, по букве, пока не разойдутся; короче шести знаков не режется. */
function shrink(a: MoneyLabel, b: MoneyLabel): boolean {
    let changed = false;
    while (clash(a, b)) {
        const l = a.name.length >= b.name.length ? a : b;
        if (l.name.length <= 6) break;
        l.name = short(l.name, l.name.length - 1);
        changed = true;
    }
    return changed;
}

/**
 * Подписи не налезают друг на друга (ревью П6): у сошедшихся по высоте и по ширине нижняя встаёт над верхней, пунктир до
 * своей вершины — длиннее. Выше `textTop` не поднимается — там «Свободно до …»; тогда короче имя.
 */
function declutter(labels: MoneyLabel[], textTop: number) {
    for (let pass = 0; pass < 8; pass++) {
        let moved = false;
        const byY = [...labels].sort((a, b) => a.y - b.y);
        for (let i = 1; i < byY.length && !moved; i++) {
            const lo = byY[i];
            for (const hi of byY.slice(0, i)) {
                if (!clash(lo, hi)) continue;
                const y = r1(hi.y - 32);
                if (y - 11 >= textTop) {
                    lo.y = y;
                    lo.lead = [lo.lead[0], lo.lead[1], lo.lead[2], r1(y + 18)];
                    moved = true;
                } else moved = shrink(lo, hi);
                if (moved) break;
            }
        }
        if (!moved) return;
    }
}

/**
 * Зона нажатия не заходит на чужую подпись: нажатие по «Основной» не раскрывает долги (ревью П6). Сверху — до низа
 * подписи над своей, снизу — до верха подписи под своей; срезанное сверху добирается вниз до 44.
 */
function clip(hit: MoneyGroup['hit'], own: MoneyLabel, others: MoneyLabel[]): MoneyGroup['hit'] {
    const near = others.filter(o => { const [o0, o1] = spanX(o); return o1 > hit.x && hit.x + hit.w > o0; });
    const top = Math.max(hit.y, ...near.filter(o => o.y < own.y).map(o => o.y + 18));
    const floor = Math.min(Infinity, ...near.filter(o => o.y > own.y).map(o => o.y - 11));
    const bottom = Math.min(floor, Math.max(hit.y + hit.h, top + 44));
    return { ...hit, y: r1(top), h: r1(bottom - top) };
}

/** Строки снизу вверх, нижняя — на месте суммы; не влезли под `textTop` — сверху вниз от строки имени. */
function placeLines(n: number, nameY: number, textTop: number): number[] {
    const up = Array.from({ length: n }, (_, i) => r1(nameY + 14 - (n - 1 - i) * LINE_STEP));
    if (!n || up[0] - 11 >= textTop) return up;
    const start = Math.max(textTop + 11, nameY);
    return Array.from({ length: n }, (_, i) => r1(start + i * LINE_STEP));
}

const over = (x: number, y: number, name: string, sum: string): MoneyLabel =>
    ({ x: r1(x), y: r1(y - 30), anchor: 'middle', lead: [r1(x), r1(y - 3), r1(x), r1(y - 12)], name, sum });

function lines(parts: { name: string; sum: number; account?: Account; item?: CapitalItem }[]): MoneyLine[] {
    const sorted = [...parts].sort((a, b) => b.sum - a.sum);
    const out: MoneyLine[] = sorted.map(p => ({ name: short(p.name, 18), sum: fmtPeak(p.sum), account: p.account, item: p.item }));
    if (out.length <= LINES) return out;
    const rest = sorted.slice(LINES - 1);
    return [...out.slice(0, LINES - 1), { name: `ещё ${rest.length}`, sum: fmtPeak(rest.reduce((s, p) => s + p.sum, 0)) }];
}

export function buildMoneyLandscape(d: MoneyData, size: MoneySize): MoneyScape {
    const f = MONEY_FRAMES[size];

    // Накопительные по убыванию: три — своими вершинами, остальные — одной «ещё N».
    const ranked = [...d.savings].sort((a, b) => b.sum - a.sum);
    const signed = ranked.slice(0, SIGNED);
    const rest = ranked.slice(SIGNED);
    const tops = [
        ...signed.map((s, i) => ({ name: short(s.name), sum: s.sum, x: f.slots[signed.length - 1][i] })),
        ...(rest.length ? [{ name: `ещё ${rest.length}`, sum: rest.reduce((s, r) => s + r.sum, 0), x: f.moreX }] : []),
    ];

    // Корнем от самой большой суммы на экране; самая большая — во всю высоту слоя.
    const vmax = Math.max(d.main, ...tops.map(t => t.sum), 1);
    const H = (v: number) => f.maxH * Math.sqrt(Math.max(0, v) / vmax);

    const mainPeak = d.main > 0 ? peak(f.mainX, H(d.main), f.mid(f.mainX), 3, true, 0.75) : null;
    const farPeaks = tops.map((t, i) => peak(t.x, H(t.sum), f.far(t.x), 11 + i));
    const layer = (pts: Pt[], fill: string, air: string, [y0, y1, opacity]: [number, number, number]): MoneyLayer =>
        ({ points: area(pts, f.h), fill, haze: { y0, y1, air, opacity } });

    const peaks: MoneyLabel[] = [
        // В минусе вершины нет, подпись — у подножия: молча пропавшая основная читалась бы «её нет» (ревью П6).
        ...(d.main !== 0 ? [over(f.mainX, f.mid(f.mainX) - H(d.main), 'Основная', fmtPeak(d.main))] : []),
        ...tops.map(t => over(t.x, f.far(t.x) - H(t.sum), t.name, fmtPeak(t.sum))),
    ];

    // Посёлок: дом, машина, остальное — у дороги; без имущества нет посёлка и дороги, ёлки на лугу остаются (T5-E5).
    const order: ThingKind[] = ['house', 'car', 'chest'];
    const drawn = [...d.things].sort((a, b) => order.indexOf(a.kind) - order.indexOf(b.kind)).slice(0, DRAWN_THINGS);
    const xs = drawn.map((_, i) => f.thingsEnd - (drawn.length - 1 - i) * 23);
    const vx = xs.length ? xs.reduce((s, x) => s + x, 0) / xs.length : f.thingsEnd - 10;
    const vy = f.meadow(vx);
    const villageLabel = drawn.length ? over(vx, Math.min(...drawn.map((t, i) => f.meadow(xs[i]) - (t.kind === 'house' ? 18 : 10))),
        d.things.length === 1 ? short(d.things[0].item.name) : 'Имущество', fmtPeak(d.things.reduce((s, t) => s + t.item.currentValue, 0))) : null;

    // Долги — дальний хребет одной суммой (Д2); из чего — по нажатию, как у посёлка.
    const debtRidge = d.debtTotal > 0
        ? area(ridge(f.debtRidge.base, f.debtRidge.peaks.map(([x, h, b, s]) => peak(x, h, b, s)), f.w), f.h) : null;
    const debtLabel: MoneyLabel | null = d.debtTotal > 0
        ? { ...f.debtLabel, lead: [...f.debtLabel.lead], anchor: 'start', name: 'Долги', sum: fmtPeak(d.debtTotal) } : null;


    const all = [...peaks, ...(villageLabel ? [villageLabel] : []), ...(debtLabel ? [debtLabel] : [])];
    const group = (l: MoneyLabel, ls: MoneyLine[], hit: MoneyGroup['hit']): MoneyGroup =>
        ({ ...l, lines: ls, lineY: placeLines(ls.length, l.y, f.textTop), hit: clip(hit, l, all.filter(o => o !== l)) });
    declutter(all, f.textTop);
    let village: MoneyGroup | null = null;
    if (villageLabel) {
        const x0 = Math.min(...xs) - 18, x1 = Math.max(...xs) + 18;
        village = group(villageLabel, lines(d.things.map(t => ({ name: t.item.name, sum: t.item.currentValue, item: t.item }))),
            { x: r1(Math.min(x0, vx - 32)), y: r1(villageLabel.y - 12), w: r1(Math.max(x1 - x0, 64)), h: r1(vy + 6 - (villageLabel.y - 12)) });
    }
    // Зона долгов — подпись и поле вокруг, 44 в высоту; до хребта не тянется: накрыла бы подпись основной (ревью П6).
    const debts = debtLabel && group(debtLabel, lines(d.debts),
        { x: debtLabel.x - 8, y: r1(debtLabel.y - 25), w: r1(Math.max(44, labelW(debtLabel.name, debtLabel.sum) + 12)), h: 44 });

    const shapes = drawn.map((t, i) => ({ kind: t.kind, ...thingShape(t.kind, xs[i], f.meadow(xs[i])) }));
    return {
        w: f.w, h: f.h, sun: f.sun, debtRidge,
        layers: [
            layer(ridge(f.far, farPeaks, f.w), LAND.far, LAND.farAir, f.haze.far),
            layer(ridge(f.mid, mainPeak ? [mainPeak] : [], f.w), LAND.mid, LAND.midAir, f.haze.mid),
            layer(sample(f.near, f.w), LAND.near, LAND.nearAir, f.haze.near),
        ],
        hillFirs: spikes(f.hillFirs, f.near),
        meadow: area(ridge(f.meadow, [], f.w), f.h),
        road: drawn.length ? f.road(vx, vy) : null,
        villageFirs: spikes(f.villageFirs(vx), f.meadow),
        things: shapes,
        peaks, village, debts,
        aria: aria(d),
    };
}

function aria(d: MoneyData): string {
    const parts = [
        d.main !== 0 ? `основная ${fmtAmount(d.main)}` : null,
        d.savings.length ? `накопительные — вершина на карту: ${d.savings.map(s => `${s.name} ${fmtAmount(s.sum)}`).join(', ')}` : 'накопительных нет',
        'карты для трат — холм с лесом',
        d.things.length ? `у дороги имущество: ${d.things.map(t => `${t.item.name} ${fmtAmount(t.item.currentValue)}`).join(', ')}` : 'имущества нет',
        d.debtTotal > 0 ? `долги ${fmtAmount(d.debtTotal)} — дальний хребет на горизонте` : 'долгов нет',
    ];
    return `Горы денег: ${parts.filter(Boolean).join('; ')}`;
}
