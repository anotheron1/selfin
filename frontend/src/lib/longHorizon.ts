import type { PocketResponse, UpcomingItem } from '../types/api';
import { fmtDayShort, fmtRub } from './format';
import { monotoneCurve } from './landscape';

/**
 * Модель долгого срока «3 мес» и «6 мес» (вариант В, механика принята владельцем 03.12):
 * 1) Компактная кривая остатка по дням со шкалой в рублях, минимумом и концом срока;
 * 2) Раскрывающиеся месяцы со сводкой и строками дней, открывающими штатный DaySheet.
 *
 * Все числа считаются строго из `PocketResponse.trajectory` с `date <= horizon.endDate` —
 * информационный хвост (§3.9) в график и месячные итоги не попадает.
 */

export type LongChartSize = 'narrow' | 'wide';

export interface LongChartFrame {
    w: number;
    h: number;
    padL: number;
    padR: number;
    padT: number;
    padB: number;
    dotR: number;
    lowR: number;
}

export const LONG_CHART_FRAMES: Record<LongChartSize, LongChartFrame> = {
    narrow: { w: 350, h: 156, padL: 54, padR: 14, padT: 22, padB: 22, dotR: 3.5, lowR: 5 },
    wide: { w: 1140, h: 204, padL: 64, padR: 20, padT: 24, padB: 24, dotR: 4, lowR: 5.5 },
};

export interface LongChartPoint {
    date: string;
    x: number;
    y: number;
    yUsual: number | null;
    balance: number;
}

export interface LongChartMarker {
    date: string;
    x: number;
    y: number;
    balance: number;
    label: string;
    labelX: number;
    labelY: number;
    anchor: 'start' | 'middle' | 'end';
}

export interface LongChartModel {
    frame: LongChartFrame;
    w: number;
    h: number;
    zeroY: number;
    mistY: number | null;
    water: boolean;
    ticks: { value: number; y: number; label: string }[];
    monthTicks: { date: string; x: number; label: string; showLabel: boolean }[];
    points: LongChartPoint[];
    linePath: string;
    areaPath: string;
    usualLinePath: string | null;
    today: { x: number; y: number; r: number } | null;
    low: LongChartMarker | null;
    end: LongChartMarker | null;
}

export interface LongMonthDayRow {
    date: string;
    dateLabel: string;
    summary: string;
    flow: string | null;
    balance: number;
    balanceText: string;
    hasEvents: boolean;
    isToday: boolean;
    isGlobalMin: boolean;
    isMonthMin: boolean;
    isHorizonEnd: boolean;
    isWater: boolean;
}

export interface LongMonthAllDay {
    date: string;
    dayNum: number;
    balance: number;
    hasEvents: boolean;
    isToday: boolean;
    isMin: boolean;
    isEnd: boolean;
    isWater: boolean;
}

export interface LongMonthSummary {
    key: string;
    title: string;
    /** Неполный первый или последний месяц срока. */
    partial: boolean;
    /** Диапазон дат для неполного месяца («2–31 дек.», «1–2 мар.», «2 мар.»); null для полного. */
    rangeLabel: string | null;
    startDate: string;
    endDate: string;
    endDateLabel: string;
    minBalance: number;
    minDate: string;
    minDateLabel: string;
    endBalance: number;
    totalIncome: number;
    totalExpense: number;
    hasWater: boolean;
    belowBuffer: boolean;
    hasGlobalMin: boolean;
    hasHorizonEnd: boolean;
    /** Мини-график в свёрнутой строке (52 × 22). */
    sparkPath: string;
    sparkZeroY: number | null;
    /** Дни с событиями плюс опорные вехи (сегодня, минимум, конец срока), даже если они пустые. */
    keyDays: LongMonthDayRow[];
    /** Все дни месяца внутри срока — для прямого открытия любого пустого дня. */
    allDays: LongMonthAllDay[];
}

const r1 = (n: number) => Math.round(n * 10) / 10;

const parseIso = (iso: string): [number, number, number] => {
    const [y, m, d] = iso.split('-').map(Number);
    return [y, m, d];
};

const monthLength = (year: number, month: number): number => new Date(year, month, 0).getDate();

const monthTitle = (iso: string): string => {
    const [y, m] = parseIso(iso);
    const raw = new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { month: 'long' });
    return raw[0].toUpperCase() + raw.slice(1);
};

const monthShort = (iso: string): string => {
    const [y, m] = parseIso(iso);
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { month: 'short' }).replace(/\.$/, '');
};

const clamp = (v: number, lo: number, hi: number) => Math.min(Math.max(v, lo), hi);

/** Компактная подпись оси в рублях: «0», «50 тыс», «1,5 млн», «−12 тыс». */
export function fmtAxisRub(value: number): string {
    const rounded = Math.round(value);
    if (rounded === 0) return '0';
    const sign = rounded < 0 ? '−' : '';
    const abs = Math.abs(rounded);
    if (abs >= 1_000_000) {
        const m = Math.round((abs / 1_000_000) * 10) / 10;
        const text = Number.isInteger(m) ? String(m) : m.toFixed(1).replace('.', ',');
        return `${sign}${text} млн`;
    }
    if (abs >= 1_000) {
        const k = Math.round((abs / 1_000) * 10) / 10;
        const text = abs >= 10_000 || Number.isInteger(k) ? String(Math.round(k)) : k.toFixed(1).replace('.', ',');
        return `${sign}${text} тыс`;
    }
    return `${sign}${abs.toLocaleString('ru-RU')}`;
}

/**
 * Честная рублёвая сетка: всегда включает 0, подбирает ровный шаг (1 / 2 / 2,5 / 5 × 10^k)
 * так, чтобы было 3–5 опорных линий без перегруза, и безопасно работает на равных/нулевых значениях.
 */
export function buildRubleTicks(minVal: number, maxVal: number): { min: number; max: number; values: number[] } {
    let lo = Math.min(0, minVal);
    let hi = Math.max(0, maxVal);
    if (lo === 0 && hi === 0) {
        return { min: 0, max: 10_000, values: [0, 5_000, 10_000] };
    }
    const rawSpan = hi - lo;
    const targetIntervals = 3;
    const rawStep = rawSpan / targetIntervals;
    const pow10 = Math.pow(10, Math.floor(Math.log10(rawStep)));
    const norm = rawStep / pow10;
    const factor = norm <= 1 ? 1 : norm <= 2 ? 2 : norm <= 2.5 ? 2.5 : norm <= 5 ? 5 : 10;
    const step = factor * pow10;

    const minTick = lo < 0 ? Math.floor(lo / step) * step : 0;
    const maxTick = hi > 0 ? Math.ceil(hi / step) * step : 0;
    const values: number[] = [];
    for (let v = minTick; v <= maxTick + step * 0.001; v += step) {
        const clean = Math.abs(v) < step * 0.001 ? 0 : Math.round(v);
        if (values[values.length - 1] !== clean) values.push(clean);
    }
    if (!values.includes(0)) {
        values.push(0);
        values.sort((a, b) => a - b);
    }
    return { min: values[0], max: values[values.length - 1], values };
}

/** Точки траектории строго внутри выбранного срока (без информационного хвоста §3.9). */
export function termTrajectory(p: PocketResponse): PocketResponse['trajectory'] {
    return p.trajectory.filter(pt => pt.date <= p.horizon.endDate);
}

/** Компактная кривая остатка со шкалой в рублях для 3 и 6 месяцев. */
export function buildLongChart(p: PocketResponse, size: LongChartSize): LongChartModel {
    const f = LONG_CHART_FRAMES[size];
    const term = termTrajectory(p);
    if (term.length === 0) {
        return {
            frame: f, w: f.w, h: f.h, zeroY: f.h - f.padB, mistY: null, water: false,
            ticks: [], monthTicks: [], points: [], linePath: '', areaPath: '', usualLinePath: null,
            today: null, low: null, end: null,
        };
    }

    const values = [0, ...term.map(t => t.balance), ...term.map(t => t.balanceWithForecast ?? t.balance)];
    if (p.buffer > 0) values.push(p.buffer);
    const minVal = Math.min(...values);
    const maxVal = Math.max(...values);
    const scale = buildRubleTicks(minVal, maxVal);
    const plotW = f.w - f.padL - f.padR;
    const plotH = f.h - f.padT - f.padB;
    const span = Math.max(scale.max - scale.min, 1);

    const xOf = (i: number) => (term.length === 1 ? f.padL : r1(f.padL + (plotW * i) / (term.length - 1)));
    const yOf = (v: number) => r1(f.padT + ((scale.max - v) / span) * plotH);

    const zeroY = yOf(0);
    const points: LongChartPoint[] = term.map((t, i) => ({
        date: t.date,
        x: xOf(i),
        y: yOf(t.balance),
        yUsual: t.balanceWithForecast == null ? null : yOf(t.balanceWithForecast),
        balance: t.balance,
    }));

    const lineCoords: [number, number][] = points.map(pt => [pt.x, pt.y]);
    const curve = monotoneCurve(lineCoords);
    const linePath = curve.replace(/^L/, 'M');
    const first = points[0];
    const last = points[points.length - 1];
    const areaPath = `M${r1(first.x)},${r1(zeroY)} ${curve} L${r1(last.x)},${r1(zeroY)} Z`;

    const hasUsual = points.some(pt => pt.yUsual != null);
    const usualLinePath = hasUsual
        ? monotoneCurve(points.map(pt => [pt.x, pt.yUsual ?? pt.y])).replace(/^L/, 'M')
        : null;

    const minLabelGap = size === 'wide' ? 54 : 36;
    const monthTicks: LongChartModel['monthTicks'] = [];
    let lastShownX = -Infinity;
    term.forEach((t, i) => {
        if (i === 0 || t.date.endsWith('-01')) {
            const x = points[i].x;
            const showLabel = x - lastShownX >= minLabelGap && x <= f.w - f.padR - 18;
            if (showLabel) lastShownX = x;
            monthTicks.push({ date: t.date, x, label: monthShort(t.date), showLabel });
        }
    });

    const lowIdx = term.findIndex(t => t.date === p.minPoint.date);
    const resolvedLowIdx = lowIdx >= 0
        ? lowIdx
        : term.reduce((best, t, i) => (t.balance < term[best].balance ? i : best), 0);
    const lowPt = points[resolvedLowIdx];

    const endIdx = term.findIndex(t => t.date === p.horizon.endDate);
    const endPt = endIdx >= 0 ? points[endIdx] : null;

    const lowLabelText = `мин ${fmtAxisRub(lowPt.balance)}`;
    const lowAnchor: LongChartMarker['anchor'] = lowPt.x < f.padL + 44 ? 'start' : lowPt.x > f.w - f.padR - 54 ? 'end' : 'middle';
    const lowLabelX = clamp(lowPt.x, f.padL + 2, f.w - f.padR - 2);
    // Если точка минимума близко к верхнему краю, подпись опускаем чуть ниже точки.
    const lowLabelY = lowPt.y < f.padT + 14 ? r1(lowPt.y + 15) : r1(lowPt.y - 8);

    const low: LongChartMarker = {
        date: lowPt.date,
        x: lowPt.x,
        y: lowPt.y,
        balance: lowPt.balance,
        label: lowLabelText,
        labelX: lowLabelX,
        labelY: lowLabelY,
        anchor: lowAnchor,
    };

    let end: LongChartMarker | null = null;
    if (endPt) {
        const closeToLow = Math.abs(endPt.x - lowPt.x) < (size === 'wide' ? 96 : 82);
        const samePoint = endPt.date === lowPt.date;
        const endLabelY = samePoint
            ? (lowLabelY < endPt.y ? r1(endPt.y + 16) : r1(endPt.y - 8))
            : closeToLow && Math.abs(endPt.y - lowPt.y) < 18
                ? r1(Math.min(endPt.y, lowPt.y) - 18)
                : endPt.y < f.padT + 14 ? r1(endPt.y + 15) : r1(endPt.y - 8);
        end = {
            date: endPt.date,
            x: endPt.x,
            y: endPt.y,
            balance: endPt.balance,
            label: `${fmtDayShort(endPt.date)} · ${fmtAxisRub(endPt.balance)}`,
            labelX: r1(endPt.x - 2),
            labelY: clamp(endLabelY, 11, f.h - f.padB - 4),
            anchor: 'end',
        };
    }

    return {
        frame: f,
        w: f.w,
        h: f.h,
        zeroY,
        mistY: p.buffer > 0 ? yOf(p.buffer) : null,
        water: minVal < 0,
        ticks: scale.values.map(v => ({ value: v, y: yOf(v), label: fmtAxisRub(v) })),
        monthTicks,
        points,
        linePath,
        areaPath,
        usualLinePath,
        today: { x: points[0].x, y: points[0].y, r: f.dotR },
        low,
        end,
    };
}

const itemTitle = (u: UpcomingItem): string => u.description?.trim() || u.categoryName?.trim() || 'Операция';

function summarizeDayItems(items: UpcomingItem[]): string {
    if (items.length === 0) return 'Плановых строк нет';
    // Показываем самую крупную строку дня первой, чтобы суть дня считывалась сразу.
    const sorted = [...items].sort((a, b) => b.amount - a.amount);
    const head = itemTitle(sorted[0]);
    return sorted.length === 1 ? head : `${head} и ещё ${sorted.length - 1}`;
}

function formatDayFlow(income: number, expense: number): string | null {
    const parts: string[] = [];
    if (income > 0) parts.push(`+${fmtRub(income)}`);
    if (expense > 0) parts.push(fmtRub(-expense));
    return parts.length > 0 ? parts.join(' · ') : null;
}

function buildSparkline(balances: number[], w = 52, h = 22): { path: string; zeroY: number | null } {
    if (balances.length === 0) return { path: '', zeroY: null };
    const pad = 2.5;
    const min = Math.min(...balances);
    const max = Math.max(...balances);
    const lo = Math.min(min, 0);
    const hi = Math.max(max, 0);
    if (balances.length === 1) {
        const y = r1(h / 2);
        return { path: `M${pad},${y} L${w - pad},${y}`, zeroY: min < 0 ? r1(pad) : null };
    }
    const span = hi - lo;
    const yOf = (v: number) => (span === 0 ? r1(h / 2) : r1(h - pad - ((v - lo) / span) * (h - pad * 2)));
    const pts = balances.map((b, i) => {
        const x = r1(pad + ((w - pad * 2) * i) / (balances.length - 1));
        return `${i === 0 ? 'M' : 'L'}${x},${yOf(b)}`;
    });
    return { path: pts.join(' '), zeroY: min < 0 ? yOf(0) : null };
}

function formatRange(startIso: string, endIso: string): string {
    if (startIso === endIso) return fmtDayShort(startIso);
    const [, , d1] = parseIso(startIso);
    return `${d1}–${fmtDayShort(endIso)}`;
}

/** Раскрывающиеся месяцы строго внутри `horizon.endDate` (без хвоста §3.9). */
export function buildLongMonths(p: PocketResponse): LongMonthSummary[] {
    const term = termTrajectory(p);
    if (term.length === 0) return [];
    const todayIso = term[0].date;

    const groups: { key: string; days: PocketResponse['trajectory'] }[] = [];
    for (const pt of term) {
        const key = pt.date.slice(0, 7);
        const last = groups[groups.length - 1];
        if (last?.key === key) last.days.push(pt);
        else groups.push({ key, days: [pt] });
    }

    return groups.map(g => {
        const first = g.days[0];
        const last = g.days[g.days.length - 1];
        const [y, m, firstDayNum] = parseIso(first.date);
        const [, , lastDayNum] = parseIso(last.date);
        const partial = firstDayNum > 1 || lastDayNum < monthLength(y, m);

        let minPt = first;
        let totalIncome = 0;
        let totalExpense = 0;
        for (const pt of g.days) {
            if (pt.balance < minPt.balance) minPt = pt;
            totalIncome += pt.income;
            totalExpense += pt.expense;
        }

        const spark = buildSparkline(g.days.map(d => d.balance));
        const keyDays: LongMonthDayRow[] = [];
        const allDays: LongMonthAllDay[] = [];

        for (const pt of g.days) {
            const [, , dayNum] = parseIso(pt.date);
            const hasEvents = pt.items.length > 0 || pt.income > 0 || pt.expense > 0;
            const isToday = pt.date === todayIso;
            const isGlobalMin = pt.date === p.minPoint.date;
            const isMonthMin = pt.date === minPt.date;
            const isHorizonEnd = pt.date === p.horizon.endDate;
            const isWater = pt.balance < 0;

            allDays.push({
                date: pt.date,
                dayNum,
                balance: pt.balance,
                hasEvents,
                isToday,
                isMin: isGlobalMin || isMonthMin,
                isEnd: isHorizonEnd,
                isWater,
            });

            if (hasEvents || isToday || isGlobalMin || isMonthMin || isHorizonEnd) {
                keyDays.push({
                    date: pt.date,
                    dateLabel: fmtDayShort(pt.date),
                    summary: summarizeDayItems(pt.items),
                    flow: formatDayFlow(pt.income, pt.expense),
                    balance: pt.balance,
                    balanceText: fmtRub(pt.balance),
                    hasEvents,
                    isToday,
                    isGlobalMin,
                    isMonthMin,
                    isHorizonEnd,
                    isWater,
                });
            }
        }

        return {
            key: g.key,
            title: monthTitle(first.date),
            partial,
            rangeLabel: partial ? formatRange(first.date, last.date) : null,
            startDate: first.date,
            endDate: last.date,
            endDateLabel: fmtDayShort(last.date),
            minBalance: minPt.balance,
            minDate: minPt.date,
            minDateLabel: fmtDayShort(minPt.date),
            endBalance: last.balance,
            totalIncome,
            totalExpense,
            hasWater: minPt.balance < 0,
            belowBuffer: p.buffer > 0 && minPt.balance >= 0 && minPt.balance < p.buffer,
            hasGlobalMin: g.days.some(d => d.date === p.minPoint.date),
            hasHorizonEnd: g.days.some(d => d.date === p.horizon.endDate),
            sparkPath: spark.path,
            sparkZeroY: spark.zeroY,
            keyDays,
            allDays,
        };
    });
}
