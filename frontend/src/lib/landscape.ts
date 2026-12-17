/**
 * Пейзаж «Сегодня» (лицо «Ж2», доски Zh2-390, Zh2-1440-7t, Zh2-G7b) — геометрия из ряда остатков `/pocket`.
 * Горы над склоном — языком Ж (канон 2026-11-19-landscape-language.md): `LAND_ART`, мини-пейзаж шапки — `MINI_ART`.
 *
 * Склон — остаток по дням на шкале от нуля; тёмный слой — тот же остаток с обычными тратами; ниже нуля — вода,
 * ниже НЗ — туман, после конца срока — дымка. Солнце — доход, которым кончается срок, с его именем (ANO-96);
 * доходы раньше — маленькие солнца без подписи. Дни срока ложатся от левого поля до правого; день дохода
 * и информационный хвост (§3.9) — за правым полем, под дымкой.
 *
 * Чистые функции: компонент только рисует то, что здесь посчитано. Спека — 2026-11-16-slice2-first-entry-today-design.md, п. 2.
 */
import { fmtDayShort } from './format';
import type { PocketResponse } from '../types/api';

export type LandSize = 'narrow' | 'wide';

export interface LandFrame {
    w: number; h: number;
    /** Поля: «сегодня» — на x0, последний день срока — на x1. */
    x0: number; x1: number;
    /** Верх самого большого остатка, ноль без воды, нижняя видимая кромка (ниже — лист). */
    topY: number; zeroBase: number; floorY: number;
    labelY: number; maxLabels: number;
    /** Солнце — диск радиуса sunR со свечением, за плечом дальней горы (язык Ж, доски T4-1 и T5-W). */
    sunY: number; sunR: number; sunInset: number; smallSunR: number;
    dotR: number; lowR: number;
}

/** Размеры — с досок: 390 × 270 (Zh2-390) и 1440 × 300 (Zh2-1440-7t); солнце — с T4-1 и T5-W. */
export const LAND_FRAMES: Record<LandSize, LandFrame> = {
    narrow: {
        w: 390, h: 270, x0: 20, x1: 370, topY: 112, zeroBase: 222, floorY: 240, labelY: 234, maxLabels: 3,
        sunY: 60, sunR: 22, sunInset: 70, smallSunR: 7, dotR: 4, lowR: 5,
    },
    wide: {
        w: 1440, h: 300, x0: 130, x1: 1310, topY: 120, zeroBase: 250, floorY: 268, labelY: 258, maxLabels: 7,
        sunY: 92, sunR: 24, sunInset: 72, smallSunR: 10, dotR: 4.5, lowR: 6,
    },
};

// ---------- Язык Ж: горы — рисунок, не данные ----------
// Канон — 2026-11-19-landscape-language.md, раздел 5: формы Ж, палитра 1 (цвета Zh2). Горы «Денег» (П6) и ночь N1 (П7)
// берут формы и цвета отсюда; значения цветов — в ds/tokens.css, днём и ночью.

type Pt = [number, number];

const r1 = (n: number) => Math.round(n * 10) / 10;

/** Какой слой каким цветом. Даль серее, ближе — насыщеннее; дымка у низа слоя — цвет воздуха (П2, П8). */
export const LAND_COLORS = {
    far: 'var(--sf-land-far)', farAir: 'var(--sf-land-far-air)',
    mid: 'var(--sf-land-mid)', midAir: 'var(--sf-land-mid-air)',
    near: 'var(--sf-land-near)', nearAir: 'var(--sf-land-near-air)',
    sun: 'var(--sf-sun-disc)', glow: 'var(--sf-sun-glow)',
    /** Даты на тёмном слое склона — тише белого (П10). */
    label: 'var(--sf-land-label)',
} as const;

const g = (x: number, c: number, w: number) => Math.exp(-(((x - c) / w) ** 2));

/** Дальние массивы — прямые грани, острые вершины (П3); средний хребет мягче. Доска T4-1, 390 × 270. */
export const FAR_RIDGE: Pt[] = [[0, 90], [44, 70], [70, 76], [112, 40], [128, 50], [150, 58], [182, 48], [206, 38], [236, 14],
    [252, 26], [266, 30], [300, 62], [330, 56], [360, 74], [390, 66]];
export const MID_RIDGE: Pt[] = [[0, 106], [34, 92], [58, 98], [96, 74], [118, 90], [160, 102], [196, 86], [214, 94], [244, 104],
    [284, 82], [300, 90], [334, 106], [364, 96], [390, 102]];

/** Ближний гребень: до 390 — T4-1, до 1208 — T5-W, последняя волна — хвост до 1440. */
export const nearRidge = (x: number) => 128 - 6 * g(x, 300, 50) + 4 * g(x, 120, 60)
    - 5 * g(x, 690, 80) + 4 * g(x, 930, 90) - 4 * g(x, 1110, 60) - 5 * g(x, 1330, 70);

/** Отдельные ели на гребне — [x, высота, ширина]: рощи и поляны, не ровным шагом (П5). До 390 — T4-1, до 1208 — T5-W. */
const FIRS: [number, number, number][] = [[214, 26, 8], [226, 18, 7], [238, 32, 9], [276, 20, 7], [290, 36, 9.5], [304, 22, 7.5],
    [352, 30, 8.5], [366, 17, 7]];
const FIRS_WIDE: [number, number, number][] = [...FIRS,
    ...FIRS.slice(2, 6).map(([x, h, w]): [number, number, number] => [x + 382, h * 0.8, w]),
    ...FIRS.map(([x, h, w], i): [number, number, number] => [x + 744 + (i % 3) * 4, h * (0.85 + 0.15 * (i % 2)), w]),
    ...FIRS.slice(4, 7).map(([x, h, w]): [number, number, number] => [x + 1060, h * 0.9, w])];

/**
 * Хребет шире 390 — кусками: как есть, зеркально и шире, ниже — по кругу (T5-W). Высоты меняются от прямой между концами
 * куска, стыки совпадают. Не растягивается: растянутая гора становится «холмиком».
 */
const PIECES: [number, number][] = [[1, 1], [1.1, 0.7], [1, 0.85]];
export function ridgeTo(pts: Pt[], width: number): Pt[] {
    const a = pts[0][1], b = pts[pts.length - 1][1];
    const out: Pt[] = [];
    for (let i = 0, x0 = 0; x0 < width; i++) {
        const [kx, ky] = PIECES[i % PIECES.length];
        const flip = i % 2 === 1;
        const piece = pts.map(([x, y]): Pt => {
            const base = a + (b - a) * x / 390;
            return [flip ? x0 + (390 - x) * kx : x0 + x * kx, base - (base - y) * ky];
        });
        if (flip) piece.reverse();
        out.push(...(i ? piece.slice(1) : piece));
        x0 += 390 * kx;
    }
    return out;
}

export interface ArtLayer {
    points: string; fill: string;
    /** Дымка у низа слоя: от прозрачного на y0 до opacity на y1 и ниже, цветом воздуха. */
    haze: { y0: number; y1: number; air: string; opacity: number };
}
export interface LandArt { w: number; h: number; layers: ArtLayer[]; firs: string }

/**
 * Горы Ж шириной w и высотой h: три слоя с дымкой и ёлки на ближнем гребне. `y` переносит высоту доски T4-1 в свою рамку;
 * `firW` — ширина ёлок к высоте (в мини-пейзаже горы ниже, ёлки уже).
 */
function art(w: number, h: number, y: (v: number) => number, firW = 1): LandArt {
    const Y = (v: number) => r1(y(v));
    const pts = (list: Pt[]) => [`${r1(list[0][0])},${h}`, ...list.map(([px, py]) => `${r1(px)},${Y(py)}`),
        `${r1(list[list.length - 1][0])},${h}`].join(' ');
    const near: Pt[] = Array.from({ length: w / 5 + 1 }, (_, i): Pt => [i * 5, nearRidge(i * 5)]);   // 390 и 1440 делятся на 5
    const firs = (w > 390 ? FIRS_WIDE : FIRS).map(([x, hh, ww]) => {
        const b = nearRidge(x);
        return `M${r1(x - ww * firW / 2)},${Y(b + 2)} L${r1(x)},${Y(b - hh)} L${r1(x + ww * firW / 2)},${Y(b + 2)} Z`;
    }).join(' ');
    const C = LAND_COLORS;
    return {
        w, h, firs,
        layers: [
            { points: pts(ridgeTo(FAR_RIDGE, w)), fill: C.far, haze: { y0: Y(30), y1: Y(120), air: C.farAir, opacity: 0.95 } },
            { points: pts(ridgeTo(MID_RIDGE, w)), fill: C.mid, haze: { y0: Y(80), y1: Y(130), air: C.midAir, opacity: 0.9 } },
            { points: pts(near), fill: C.near, haze: { y0: Y(118), y1: Y(150), air: C.nearAir, opacity: 0.35 } },
        ],
    };
}

/** Горы «Сегодня» и первого входа: 390 — доска T4-1 как есть; 1440 — куски хребта, на 34 ниже, как T5-W. */
export const LAND_ART: Record<LandSize, LandArt> = {
    narrow: art(390, 270, v => v),
    wide: art(1440, 300, v => v + 34),
};

/**
 * Мини-пейзаж шапки Ш1 (решение 42): те же горы Ж без склона и солнца, сжатые втрое, ближний гребень — на 84 из 104: над листом экрана (он заходит на 14).
 * Ширина 1440 рисуется от левого края без растяжения: на 390 видна доска T4-1, на 1440 — куски хребта.
 * ponytail: шире 1440 горы растут вместе с шириной, с 2560 верх массивов срезается — тогда рисовать MINI_ART шире.
 */
export const MINI_ART = art(1440, 104, v => 84 + (v - 128) / 3, 0.55);

export interface LandPoint { date: string; x: number; y: number; yUsual: number | null }

export interface LandscapeModel {
    frame: LandFrame;
    w: number; h: number;
    zeroY: number;
    yOf: (balance: number) => number;
    points: LandPoint[];
    slopePath: string;
    usualPath: string | null;
    /** Верх тумана ниже НЗ; null — НЗ нет. Туман — от него до нуля. */
    mistY: number | null;
    water: boolean;
    /** Начало дымки после срока; null — хвоста нет. */
    hazeX: number | null;
    sun: { x: number; y: number; r: number; caption: string; captionY: number } | null;
    smallSuns: { x: number; y: number; r: number }[];
    today: { x: number; y: number; r: number };
    low: { x: number; y: number; r: number } | null;
    labels: { x: number; text: string; anchor: 'start' | 'middle' | 'end' }[];
}

/**
 * Монотонная кубическая кривая (Фриче — Карлсон) через точки, начиная с первой: «L x,y C …».
 * Обрыв на крупный платёж не даёт горбов выше и ниже соседних дней — склон не врёт об остатке.
 */
export function monotoneCurve(pts: [number, number][]): string {
    if (pts.length === 0) return '';
    const n = pts.length;
    let d = `L${r1(pts[0][0])},${r1(pts[0][1])}`;
    if (n === 1) return d;
    const h: number[] = [];
    const m: number[] = [];
    for (let i = 0; i < n - 1; i++) {
        h.push(pts[i + 1][0] - pts[i][0]);
        m.push(h[i] === 0 ? 0 : (pts[i + 1][1] - pts[i][1]) / h[i]);
    }
    const t: number[] = new Array(n);
    t[0] = m[0];
    t[n - 1] = m[n - 2];
    for (let i = 1; i < n - 1; i++) {
        const s0 = m[i - 1], s1 = m[i];
        if (s0 * s1 <= 0) { t[i] = 0; continue; }
        const p = (s0 * h[i] + s1 * h[i - 1]) / (h[i - 1] + h[i]);
        t[i] = (Math.sign(s0) + Math.sign(s1)) * Math.min(Math.abs(s0), Math.abs(s1), 0.5 * Math.abs(p));
    }
    // Концы: касательная не круче, чем позволяет монотонность отрезка.
    if (Math.sign(t[0]) !== Math.sign(m[0])) t[0] = 0;
    if (Math.sign(t[n - 1]) !== Math.sign(m[n - 2])) t[n - 1] = 0;
    for (let i = 0; i < n - 1; i++) {
        const [x0, y0] = pts[i];
        const [x1, y1] = pts[i + 1];
        const k = h[i] / 3;
        d += ` C${r1(x0 + k)},${r1(y0 + t[i] * k)} ${r1(x1 - k)},${r1(y1 - t[i + 1] * k)} ${r1(x1)},${r1(y1)}`;
    }
    return d;
}

function area(frame: LandFrame, pts: [number, number][]): string {
    const first = pts[0];
    const last = pts[pts.length - 1];
    return `M0,${frame.h} L0,${r1(first[1])} ${monotoneCurve(pts)} L${frame.w},${r1(last[1])} L${frame.w},${frame.h} Z`;
}

const incomeName = (p: PocketResponse['trajectory'][number]): string | null => {
    const inc = p.items.find(i => i.type === 'INCOME');
    if (!inc) return null;
    return inc.description?.trim() || inc.categoryName || null;
};

export function buildLandscape(p: PocketResponse, size: LandSize): LandscapeModel {
    const f = LAND_FRAMES[size];
    const traj = p.trajectory;

    // Шкала от нуля: одна на оба направления, чтобы глубина воды была честной.
    const values = [0, ...traj.map(t => t.balance), ...traj.map(t => t.balanceWithForecast ?? t.balance)];
    if (p.buffer > 0) values.push(p.buffer);
    const max = Math.max(...values, 1);
    const min = Math.min(...values);
    let k = (f.zeroBase - f.topY) / max;
    let zeroY = f.zeroBase;
    if (min < 0 && f.zeroBase - min * k > f.floorY) {
        k = (f.floorY - f.topY) / (max - min);
        zeroY = f.topY + max * k;
    }
    const yOf = (b: number) => zeroY - b * k;

    // Дни срока — от x0 до x1; день дохода, которым кончается срок, и хвост — за x1.
    const endIdx = Math.max(0, traj.findIndex(t => t.date === p.horizon.endDate));
    const endsWithIncome = traj[endIdx] && traj[endIdx].income > 0 && endIdx > 0;
    const lastTerm = endsWithIncome ? endIdx - 1 : (traj.findIndex(t => t.date === p.horizon.endDate) >= 0 ? endIdx : traj.length - 1);
    const tail = traj.length - 1 - lastTerm;
    const xOf = (i: number) => {
        if (i <= lastTerm) return lastTerm === 0 ? f.x0 : r1(f.x0 + (f.x1 - f.x0) * i / lastTerm);
        return r1(f.x1 + (f.w - f.x1) * (i - lastTerm) / tail);
    };

    const points: LandPoint[] = traj.map((t, i) => ({
        date: t.date, x: xOf(i), y: yOf(t.balance),
        yUsual: t.balanceWithForecast == null ? null : yOf(t.balanceWithForecast),
    }));
    const hasUsual = traj.some(t => t.balanceWithForecast != null);

    const sunPoint = endsWithIncome ? traj[endIdx] : null;
    const sunName = sunPoint ? incomeName(sunPoint) : null;
    const sun = sunPoint ? {
        x: f.x1 - f.sunInset, y: f.sunY, r: f.sunR,
        caption: sunName ? `${sunName} · ${fmtDayShort(sunPoint.date)}` : fmtDayShort(sunPoint.date),
        captionY: f.sunY + f.sunR + 15,
    } : null;
    const smallSuns = traj.flatMap((t, i) => (t.income > 0 && i !== endIdx && i > 0)
        ? [{ x: points[i].x, y: r1(points[i].y - f.smallSunR - 8), r: f.smallSunR }] : []);

    const lowIdx = traj.findIndex(t => t.date === p.minPoint.date);
    const low = lowIdx >= 0 ? { x: points[lowIdx].x, y: yOf(p.minPoint.balance), r: f.lowR } : null;

    return {
        frame: f, w: f.w, h: f.h, zeroY, yOf, points,
        slopePath: area(f, points.map(pt => [pt.x, pt.y])),
        usualPath: hasUsual ? area(f, points.map(pt => [pt.x, pt.yUsual ?? pt.y])) : null,
        mistY: p.buffer > 0 ? yOf(p.buffer) : null,
        water: min < 0,
        hazeX: tail > 0 ? f.x1 : null,
        sun, smallSuns,
        today: { x: points[0]?.x ?? f.x0, y: points[0]?.y ?? zeroY, r: f.dotR },
        low,
        labels: dayLabels(traj.slice(0, lastTerm + 1).map(t => t.date), xOf, f.maxLabels),
    };
}

/** «сегодня» слева, последний день срока справа, между ними — ровным шагом, сколько влезает. */
function dayLabels(dates: string[], xOf: (i: number) => number, maxLabels: number): LandscapeModel['labels'] {
    const last = dates.length - 1;
    if (last < 0) return [];
    if (last === 0) return [{ x: xOf(0), text: 'сегодня', anchor: 'start' }];
    const step = Math.max(1, Math.ceil(last / (maxLabels - 1)));
    const idx: number[] = [];
    for (let i = 0; i < last; i += step) idx.push(i);
    if (idx.length > 1 && last - idx[idx.length - 1] < step / 2) idx.pop();
    idx.push(last);
    return idx.map(i => ({
        x: xOf(i),
        text: i === 0 ? 'сегодня' : fmtDayShort(dates[i]),
        anchor: i === 0 ? 'start' : i === last ? 'end' : 'middle',
    }));
}
