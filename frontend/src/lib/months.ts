import { periodRange } from './periodRange';

/**
 * «По месяцам» — третья вкладка «Журнала» (срез 5, пп. 15–18; решения 68, 69). Месяц — с нуля, как у MonthPicker.
 * Месяцы до первой записи режет сервер (п. 4): фронт рисует ровно `months` отчёта и их не досчитывает.
 */
export type MonthsPeriod = '3m' | '6m' | 'year';
export type MonthsView = 'bars' | 'cells';

export const PERIODS: readonly { value: MonthsPeriod; label: string }[] = [
    { value: '3m', label: '3 мес' },
    { value: '6m', label: '6 мес' },
    { value: 'year', label: 'Год' },
];

/** Окно запроса: «3 мес» и «6 мес» кончаются выбранным месяцем, «Год» — январь — декабрь выбранного года. */
export function monthsWindow(period: MonthsPeriod, year: number, month: number): { startDate: string; endDate: string } {
    if (period === 'year') return { startDate: `${year}-01-01`, endDate: `${year}-12-31` };
    return periodRange(period === '3m' ? 3 : 6, new Date(year, month, 1));
}

const monthName = (year: number, month: number) => new Date(year, month, 1).toLocaleDateString('ru-RU', { month: 'long' });

const monthShort = (year: number, month: number) => new Date(year, month, 1).toLocaleDateString('ru-RU', { month: 'short' });

/**
 * Надпись окна: «май – октябрь 2026», у «Года» — «2026». Через год — короткими именами, «сент. 2026 – февр. 2027»:
 * полными строка не помещается в 390 и страница уезжает вбок (ревью PR 2, замер — 379 px из 358).
 */
export function windowTitle(period: MonthsPeriod, year: number, month: number): string {
    if (period === 'year') return String(year);
    const start = new Date(year, month - (period === '3m' ? 2 : 5), 1);
    return start.getFullYear() === year
        ? `${monthName(year, start.getMonth())} – ${monthName(year, month)} ${year}`
        : `${monthShort(start.getFullYear(), start.getMonth())} ${start.getFullYear()} – ${monthShort(year, month)} ${year}`;
}

/** Вид следует за периодом, значок подменяет до смены периода (решение 69, как календарь «Сегодня»). */
export const monthsView = (period: MonthsPeriod, manual: MonthsView | null): MonthsView =>
    manual ?? (period === 'year' ? 'cells' : 'bars');

/** «Итоги месяца» месяца; с категорией — с её листом (PR 3, до него — итоги месяца). */
export function monthLink(month: string, category?: string): string {
    const q = new URLSearchParams({ month });
    if (category) q.set('category', category);
    return `/analytics?${q}`;
}

/** «2026-10» — из года и месяца с нуля. */
export const ym = (year: number, month: number) => `${year}-${String(month + 1).padStart(2, '0')}`;

/** «октябрь 2026» из «2026-10». */
export const monthLabel = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return `${monthName(y, m - 1)} ${y}`;
};

/** Месяц из адреса «Итогов месяца» (`?month=2026-10`); чужое — `null`, то есть текущий. */
export const monthParam = (raw: string | null): string | null =>
    raw && /^\d{4}-(0[1-9]|1[0-2])$/.test(raw) ? raw : null;

/** Месяц относительно сегодня: прошёл, идёт, впереди. */
export type MonthState = 'past' | 'now' | 'ahead';
export const monthState = (month: string, today: string): MonthState => {
    const now = today.slice(0, 7);
    return month < now ? 'past' : month === now ? 'now' : 'ahead';
};

/**
 * Ступень клетки «Года», 1…5: сколько ушло относительно самой строки (решение 69, в строке — только «меньше — больше»).
 * Шкала — прошедшие месяцы с записями: недописанный идущий месяц её не сжимает, а сам встаёт на неё. Один месяц или
 * одинаковые суммы — средняя ступень. `null` — записей нет или месяц впереди.
 */
export function rowLevels(values: (number | null)[], states: MonthState[]): (number | null)[] {
    const past = values.filter((v, i): v is number => states[i] === 'past' && !!v);
    const lo = Math.min(...past), hi = Math.max(...past);
    return values.map((v, i) => {
        if (!v || states[i] === 'ahead') return null;
        if (!(hi > lo)) return 3;
        return 1 + Math.max(0, Math.min(4, Math.floor((4.99 * (v - lo)) / (hi - lo))));
    });
}

const monthGen = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { day: 'numeric', month: 'long' }).split(' ')[1];
};

/** Первый месяц отчёта позже начала окна — записи начались внутри окна: «марта». Иначе `null`. */
export function firstMonthInside(months: string[], startDate: string): string | null {
    return months.length > 0 && months[0] > startDate.slice(0, 7) ? monthGen(months[0]) : null;
}
