import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ChartNoAxesColumn, LayoutGrid } from 'lucide-react';
import { Button, Choices } from '@/ds';
import { cn } from '@/lib/utils';
import { fetchEventMonths, fetchMultiMonthReport } from '../api';
import { CHANGED } from '../api/client';
import MonthPicker from '../components/journal/MonthPicker';
import { todayIso } from '../lib/factDate';
import { fmtNum } from '../lib/format';
import {
    PERIODS, firstMonthInside, monthLabel, monthLink, monthState, monthsView, monthsWindow, rowLevels, windowTitle, ym,
    type MonthsPeriod, type MonthsView,
} from '../lib/months';
import type { MultiMonthReport, MultiMonthRow, MultiMonthRowType } from '../types/api';

/**
 * «По месяцам» — третья вкладка «Журнала» (срез 5, пп. 15–18; решения 68, 69; доски S5-P1, S5-P2, S5-X2, S5-X3).
 * «3 мес» и «6 мес» — столбцы и под ними таблица, «Год» — клетками; значок подменяет вид до смены периода. Нажатие на
 * месяц — его «Итоги месяца». Выбранный период между входами не запоминается.
 */

const shortMonth = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { month: 'short' });
};

const byMonth = (report: MultiMonthReport, type: MultiMonthRowType) =>
    new Map(report.rows.find(r => r.type === type)?.values.map(v => [v.month, v]) ?? []);

/** Столбцы: ушло заливкой, по плану пунктиром, пришло кружком; сумма «ушло» — над самым высоким из трёх. */
export function Bars({ report, selected }: { report: MultiMonthReport; selected: string }) {
    const out = byMonth(report, 'TOTAL_EXPENSE'), inc = byMonth(report, 'TOTAL_INCOME');
    const crowded = report.months.length > 10;
    const cols = report.months.map(m => ({
        m, out: out.get(m)?.actual ?? null, plan: out.get(m)?.planned ?? 0, income: inc.get(m)?.actual ?? null,
    }));
    const max = Math.max(1, ...cols.flatMap(c => [c.out ?? 0, c.plan, c.income ?? 0]));
    const pct = (v: number) => `${(v / max) * 100}%`;
    return (
        <div className="mt-4 flex h-[194px] lg:h-[256px]">
            {cols.map(c => {
                const on = c.m === selected;
                const top = Math.max(c.out ?? 0, c.plan, c.income ?? 0);
                const said = [c.out != null && `ушло ${fmtNum(c.out)}`, `по плану ${fmtNum(c.plan)}`, c.income != null && `пришло ${fmtNum(c.income)}`];
                return (
                    <Link key={c.m} to={monthLink(c.m)} aria-label={`${monthLabel(c.m)}: ${said.filter(Boolean).join(', ')}`}
                        className="flex min-w-0 flex-1 flex-col">
                        <span className="relative mt-[22px] flex-1 border-b border-sf-rule">
                            {c.plan > 0 && <span data-plan className="absolute bottom-0 left-1/2 w-6 -translate-x-1/2 rounded-[5px] border-[1.2px] border-dashed border-sf-ink opacity-[.55] lg:w-16"
                                style={{ height: pct(c.plan) }} />}
                            {c.out != null && <span data-out className={cn('absolute bottom-0 left-1/2 w-[18px] -translate-x-1/2 rounded-[4px] lg:w-14',
                                on ? 'bg-sf-accent' : 'bg-[color-mix(in_srgb,var(--sf-accent)_45%,var(--sf-page))]')}
                                style={{ height: pct(c.out) }} />}
                            {c.income != null && <span data-in className="absolute left-1/2 size-[7px] -translate-x-1/2 translate-y-1/2 rounded-full border-2 border-sf-accent bg-sf-page lg:size-2"
                                style={{ bottom: pct(c.income) }} />}
                            {/* На 390 сумма — только у выбранного месяца, двенадцать подписей не помещаются (S5-P1); на 1440 — у всех (S5-X2). */}
                            {c.out != null && <span className={cn('absolute left-1/2 -translate-x-1/2 whitespace-nowrap text-sf-caption tabular-nums lg:text-sf-label',
                                on ? 'text-sf-ink' : 'hidden text-sf-muted lg:block')}
                                style={{ bottom: `calc(${pct(top)} + 8px)` }}>{fmtNum(c.out)}</span>}
                        </span>
                        <span className={cn('pt-1 text-center text-sf-caption lg:text-sf-label', on ? 'font-semibold text-sf-ink' : 'text-sf-muted')}>
                            {/* Одиннадцать и двенадцать месяцев на 390 словами слипаются («февр.», «сент.» в 30 px) — буквой, как клетки «Года». */}
                            {crowded ? <><span className="lg:hidden">{shortMonth(c.m)[0].toUpperCase()}</span><span className="hidden lg:inline">{shortMonth(c.m)}</span></> : shortMonth(c.m)}
                        </span>
                    </Link>
                );
            })}
        </div>
    );
}

function Swatch({ className, style }: { className: string; style?: React.CSSProperties }) {
    return <span aria-hidden="true" className={cn('inline-block shrink-0', className)} style={style} />;
}

function BarsLegend() {
    return (
        <div className="mt-2 flex flex-wrap gap-x-3.5 gap-y-1 text-sf-label text-sf-muted">
            <span className="flex items-center gap-1.5"><Swatch className="size-3 rounded-[3px] bg-sf-accent" />ушло</span>
            <span className="flex items-center gap-1.5"><Swatch className="size-3 rounded-[3px] border-[1.2px] border-dashed border-sf-ink" />по плану</span>
            <span className="flex items-center gap-1.5"><Swatch className="size-[9px] rounded-full border-2 border-sf-accent" />пришло</span>
            <span className="hidden lg:inline">нажми на месяц — его итоги</span>
        </div>
    );
}

/**
 * «Куплено частями» (решение 72): подпись сервера — «Куплено в кредит»; его правка — вместе с сервером в PR 3 решения 73
 * (владелец 01.12), тогда фронт вернётся к подписи сервера.
 */
const CREDIT_ROW = 'Куплено частями';

/** Строка таблицы (п. 18): запись крупно, план мелко; доход — цветом дохода. */
function MonthsRow({ row, months }: { row: MultiMonthRow; months: string[] }) {
    const total = row.type !== 'CATEGORY';
    const isIncome = row.type === 'TOTAL_INCOME' || row.categoryType === 'INCOME';
    // Р4: «Доходы минус расходы» — обычным цветом. Цвет дохода — не оценка; красный минус и зелёный плюс у разницы
    // оценивали бы месяц (правило 12).
    const actualColor = isIncome ? 'font-medium text-sf-accent' : '';
    const values = new Map(row.values.map(v => [v.month, v]));
    return (
        <tr className={cn('border-b border-sf-rule', total && 'bg-sf-plate')}>
            <th scope="row" className={cn('sticky left-0 z-10 whitespace-nowrap py-1.5 pl-4 pr-2.5 text-left text-sf-control lg:pl-3.5',
                total ? 'bg-sf-plate font-semibold' : 'bg-sf-page font-normal')}>
                {!total && <span className="mr-1 text-sf-muted">└</span>}{row.type === 'TOTAL_CREDIT' ? CREDIT_ROW : row.label}
            </th>
            {months.map(m => {
                const v = values.get(m);
                return (
                    <td key={m} className="whitespace-nowrap px-2.5 py-1.5 text-right align-top">
                        <span className={cn('block text-sf-control', actualColor)}>{v?.actual != null ? fmtNum(v.actual) : '—'}</span>
                        {/* У «Куплено частями» плана нет: отметки «частями» у строки плана не бывает (срез 4). */}
                        {v && row.type !== 'TOTAL_CREDIT' && <span className="block text-sf-caption text-sf-muted">{fmtNum(v.planned)}</span>}
                    </td>
                );
            })}
        </tr>
    );
}

/** Таблица под столбцами: на 390 открыта на последнем месяце, колонка статей стоит на месте; на 1440 — без прокрутки. */
export function MonthsTable({ report, selected }: { report: MultiMonthReport; selected: string }) {
    const scroller = useRef<HTMLDivElement>(null);
    // К последнему месяцу — когда сменились месяцы, а не когда те же числа перечитаны после записи.
    const months = report.months.join();
    useEffect(() => {
        const el = scroller.current;
        if (el) el.scrollLeft = el.scrollWidth;
    }, [months]);
    return (
        <>
            <div ref={scroller} className="-mx-4 mt-5 overflow-x-auto lg:mx-0">
                <table className="w-full border-collapse font-sf tabular-nums">
                    <thead>
                        <tr className="border-b border-sf-rule">
                            <th className="sticky left-0 z-10 bg-sf-page py-1.5 pl-4 pr-2.5 text-left text-sf-label font-normal text-sf-muted lg:pl-3.5">Статья</th>
                            {report.months.map(m => (
                                <th key={m} className="min-w-[70px] px-2.5 py-1.5 text-right text-sf-label font-normal">
                                    <Link to={monthLink(m)} className={m === selected ? 'font-semibold text-sf-ink' : 'text-sf-muted'}>{shortMonth(m)}</Link>
                                </th>
                            ))}
                        </tr>
                    </thead>
                    <tbody>
                        {report.rows.map((row, i) => <MonthsRow key={i} row={row} months={report.months} />)}
                    </tbody>
                </table>
            </div>
            <p className="pt-1.5 text-sf-label text-sf-muted lg:px-3.5">В клетке — записано, под ним — по плану.</p>
        </>
    );
}

/** Пять ступеней клетки, как у календаря «Сегодня». */
const CELL_SCALE = ['var(--sf-cell-1)', 'var(--sf-cell-2)', 'var(--sf-cell-3)', 'var(--sf-cell-4)', 'var(--sf-cell-5)'];
const CELL = 'min-w-0 flex-1 max-w-6 lg:w-[30px] lg:max-w-none lg:flex-none';

/** «Год» клетками: строки — «Ушло всего» и категории расходов, колонки — месяцы; насыщенность — по самой строке. */
export function YearCells({ report, selected, today, before }: {
    report: MultiMonthReport; selected: string; today: string;
    /** «марта», если записи начались внутри окна. */
    before: string | null;
}) {
    const states = report.months.map(m => monthState(m, today));
    /** Строка клеток; без категории — «Ушло всего»: жирным, нажатие — итоги месяца целиком. */
    const line = (row: MultiMonthRow, name: string, category?: string) => {
        const actual = new Map(row.values.map(v => [v.month, v.actual]));
        const values = report.months.map(m => actual.get(m) ?? null);
        const levels = rowLevels(values, states);
        // Ступень видна только цветом — диктору сумма словами (ревью PR 2).
        const said = (i: number) => values[i] ? fmtNum(values[i]!) : states[i] === 'ahead' ? 'впереди' : 'записей нет';
        return (
            <div key={row.label} className="flex items-center gap-1.5 py-[3px]">
                <span className={cn('w-[104px] shrink-0 text-sf-label lg:w-[200px] lg:text-sf-control', !category && 'font-semibold')}>{name}</span>
                <span className="flex min-w-0 flex-1 gap-0.5 lg:flex-none">
                    {report.months.map((m, i) => (
                        <Link key={m} to={monthLink(m, category)} aria-label={`${name}, ${monthLabel(m)} — ${said(i)}`}
                            className={cn(CELL, 'aspect-square rounded-[6px]',
                                states[i] === 'ahead' ? 'border-[1.5px] border-dashed border-[var(--sf-bar-go)]' : levels[i] == null && 'bg-sf-chip',
                                states[i] === 'now' && 'shadow-[inset_0_0_0_1.5px_var(--sf-accent)]')}
                            style={levels[i] != null ? { background: CELL_SCALE[levels[i]! - 1] } : undefined} />
                    ))}
                </span>
            </div>
        );
    };
    const total = report.rows.find(r => r.type === 'TOTAL_EXPENSE');
    const cats = report.rows.filter(r => r.type === 'CATEGORY' && r.categoryType === 'EXPENSE');
    return (
        <div className="mt-4 lg:w-fit">
            <div className="flex gap-1.5">
                <span className="w-[104px] shrink-0 lg:w-[200px]" />
                <span className="flex min-w-0 flex-1 gap-0.5 lg:flex-none">
                    {report.months.map(m => (
                        <span key={m} className={cn(CELL, 'text-center text-sf-caption', m === selected ? 'font-bold text-sf-ink' : 'text-sf-muted')}>
                            <span className="lg:hidden">{shortMonth(m)[0].toUpperCase()}</span>
                            <span className="hidden lg:inline">{shortMonth(m)}</span>
                        </span>
                    ))}
                </span>
            </div>
            {total && line(total, 'Ушло всего')}
            <div className="my-0.5 h-px bg-sf-rule" />
            {cats.map(c => line(c, c.label, c.label))}
            <div className="mt-2 flex flex-col gap-1.5 text-sf-caption text-sf-muted">
                <span className="flex items-center gap-1">в строке: меньше
                    {CELL_SCALE.map(c => <Swatch key={c} className="size-2.5 rounded-[3px]" style={{ background: c }} />)}
                    больше</span>
                <span className="flex items-center gap-1.5">
                    <Swatch className="size-2.5 rounded-[3px] shadow-[inset_0_0_0_1.5px_var(--sf-accent)]" />месяц идёт
                    <Swatch className="ml-2 size-2.5 rounded-[3px] border-[1.5px] border-dashed border-[var(--sf-bar-go)]" />впереди
                </span>
            </div>
            <p className="mt-2 text-sf-label text-sf-muted">
                Нажми на клетку — итоги этой категории за тот месяц.{before && ` До ${before} записей нет — колонок нет.`}
            </p>
        </div>
    );
}

export default function Months({ refreshSignal }: { refreshSignal?: number }) {
    const now = new Date();
    const [period, setPeriod] = useState<MonthsPeriod>('6m');
    const [manual, setManual] = useState<MonthsView | null>(null);
    const [{ year, month }, setSelected] = useState({ year: now.getFullYear(), month: now.getMonth() });
    const { startDate, endDate } = monthsWindow(period, year, month);
    const window_ = `${startDate}/${endDate}`;
    // Отчёт — вместе с окном, к которому прочитан: смена окна — «Загрузка...», а перечитывание того же окна после записи
    // (refreshSignal, CHANGED — как у «Денег») меняет числа на месте, без мигания и без сброса прокрутки таблицы.
    const [loaded, setLoaded] = useState<{ window: string; report: MultiMonthReport } | null>(null);
    const [failed, setFailed] = useState<string | null>(null);
    const [again, setAgain] = useState(0);

    useEffect(() => {
        let live = true;
        fetchMultiMonthReport(startDate, endDate).then(
            r => { if (live) { setLoaded({ window: window_, report: r }); setFailed(null); } },
            () => { if (live) setFailed(window_); });
        return () => { live = false; };
    }, [startDate, endDate, window_, refreshSignal, again]);

    useEffect(() => {
        const reload = () => setAgain(n => n + 1);
        window.addEventListener(CHANGED, reload);
        return () => window.removeEventListener(CHANGED, reload);
    }, []);

    const report = loaded?.window === window_ ? loaded.report : null;

    const view = monthsView(period, manual);
    const selected = ym(year, month);
    const before = report && firstMonthInside(report.months, startDate);
    const periodLabel = PERIODS.find(p => p.value === period)!.label;

    return (
        <div className="px-4 pb-8 pt-3 font-sf text-sf-ink lg:pt-4">
            <div className="flex items-center gap-3">
                <Choices name="months-period" label="Период" look="chip" size="control" value={period}
                    onChange={v => { setPeriod(v as MonthsPeriod); setManual(null); }} options={PERIODS} />
                <Choices name="months-view" label="Вид" value={view} onChange={v => setManual(v as MonthsView)}
                    className="ml-auto w-[92px] shrink-0 lg:ml-0"
                    options={[
                        { value: 'bars', label: <><ChartNoAxesColumn size={18} strokeWidth={1.8} aria-hidden="true" /><span className="sr-only">Столбцами</span></> },
                        { value: 'cells', label: <><LayoutGrid size={18} strokeWidth={1.7} aria-hidden="true" /><span className="sr-only">Клетками</span></> },
                    ]} />
            </div>
            <div className="mt-3">
                <MonthPicker year={year} month={month} title={windowTitle(period, year, month)} byYear={period === 'year'}
                    onChange={(y, m) => setSelected({ year: y, month: m })} loadMonths={fetchEventMonths} />
            </div>
            {!report && failed === window_ && (
                <div role="alert" className="flex flex-col items-center gap-3 py-10 text-center text-sf-body text-sf-muted">
                    Не удалось загрузить
                    <Button size="s" onClick={() => { setFailed(null); setAgain(n => n + 1); }}>Повторить</Button>
                </div>
            )}
            {!report && failed !== window_ && <p className="animate-pulse py-10 text-center text-sf-note text-sf-muted">Загрузка...</p>}
            {report && report.months.length === 0 && <p className="py-10 text-center text-sf-body text-sf-muted">В эти месяцы записей нет.</p>}
            {report && report.months.length > 0 && (view === 'bars'
                ? <>
                    <Bars report={report} selected={selected} />
                    <BarsLegend />
                    {before && <p className="mt-1.5 text-sf-label text-sf-muted">{periodLabel} — с {before}: раньше записей нет, пустых месяцев не рисуем.</p>}
                    <MonthsTable report={report} selected={selected} />
                </>
                : <YearCells report={report} selected={selected} today={todayIso(now)} before={before} />)}
        </div>
    );
}
