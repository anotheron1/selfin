import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ChartNoAxesColumn, ChevronRight, LayoutGrid, List } from 'lucide-react';
import { Button, Choices, Plate, buttonVariants } from '@/ds';
import { cn } from '@/lib/utils';
import { fetchCapitalTrajectory, fetchCategories, fetchEventMonths, fetchMultiMonthReport } from '../api';
import { CHANGED } from '../api/client';
import FormSheet from '../components/FormSheet';
import { HintRow, loadPlanHints, PutSheet, type PlanHintsData } from '../components/analytics/PlanHints';
import MonthPicker from '../components/journal/MonthPicker';
import { todayIso } from '../lib/factDate';
import { fmtAmount, fmtNum } from '../lib/format';
import { loadHints } from '../lib/hints';
import { journalLink } from '../lib/journalSearch';
import { kindOf } from '../lib/monthTotals';
import {
    PERIODS, average, cardsByMonth, cardsLine, cardsPhrase, categoryMonths, categoryPhrase, extremesPhrase, firstMonthInside,
    monthLabel, monthLink, monthState, monthsView, monthsWindow, pastMonths, rowLevels, sheetHint, usualLabel, windowAverages,
    windowPlateTitle, windowTitle, ym, type MonthsPeriod, type MonthsView,
} from '../lib/months';
import { roundUsual, type PlanHint } from '../lib/planHints';
import { PRIORITY_DOT_CONFIG } from '../lib/priority';
import { monthWord, type Phrase } from '../lib/years';
import type { Category, HintsSettings, MultiMonthReport, MultiMonthRow, MultiMonthRowType } from '../types/api';

/**
 * «По месяцам» — третья вкладка «Журнала» (срез 5, пп. 15–18; решения 68, 69; доски S5-P1, S5-P2, S5-X2, S5-X3).
 * «3 мес» и «6 мес» — столбцы и под ними таблица, «Год» — клетками; значок подменяет вид до смены периода. Нажатие на
 * месяц — его «Итоги месяца». Выбранный период между входами не запоминается.
 *
 * П8.2 (спека 2026-12-18-p8-totals-design.md, раздел 4; доски P8-P1, P8-P2, P8-X2): три фразы окна над столбцами,
 * линия «на картах на конец месяца», колонка «в среднем», строка категории открывает её лист по месяцам.
 */

const shortMonth = (month: string) => {
    const [y, m] = month.split('-').map(Number);
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { month: 'short' });
};

const byMonth = (report: MultiMonthReport, type: MultiMonthRowType) =>
    new Map(report.rows.find(r => r.type === type)?.values.map(v => [v.month, v]) ?? []);

/**
 * Столбцы: ушло заливкой, по плану пунктиром, пришло кружком; сумма «ушло» — над самым высоким из трёх. «На картах на
 * конец месяца» (П8.2, п. 4.2) — линией в той же шкале, что столбцы: число у выбранного месяца, отрезок — от месяца к
 * следующему; ниже нуля линия лежит на нуле.
 */
export function Bars({ report, selected, cards }: { report: MultiMonthReport; selected: string; cards?: (number | null)[] }) {
    const out = byMonth(report, 'TOTAL_EXPENSE'), inc = byMonth(report, 'TOTAL_INCOME');
    const crowded = report.months.length > 10;
    const cols = report.months.map((m, i) => ({
        m, out: out.get(m)?.actual ?? null, plan: out.get(m)?.planned ?? 0, income: inc.get(m)?.actual ?? null,
        card: cards?.[i] ?? null, next: cards?.[i + 1] ?? null,
    }));
    const max = Math.max(1, ...cols.flatMap(c => [c.out ?? 0, c.plan, c.income ?? 0, c.card ?? 0]));
    const lvl = (v: number) => (Math.max(0, v) / max) * 100;
    const pct = (v: number) => `${lvl(v)}%`;
    return (
        <div className="mt-4 flex h-[194px] lg:h-[256px]">
            {cols.map(c => {
                const on = c.m === selected;
                const top = Math.max(c.out ?? 0, c.plan, c.income ?? 0);
                const said = [c.out != null && `ушло ${fmtNum(c.out)}`, `по плану ${fmtNum(c.plan)}`, c.income != null && `пришло ${fmtNum(c.income)}`,
                    c.card != null && `на картах ${fmtNum(c.card)}`];
                return (
                    <Link key={c.m} to={monthLink(c.m)} aria-label={`${monthLabel(c.m)}: ${said.filter(Boolean).join(', ')}`}
                        className="flex min-w-0 flex-1 flex-col">
                        <span className="relative mt-[22px] flex-1 border-b border-sf-rule">
                            {/* Отрезок к следующему месяцу: колонки равной ширины, от середины этой до середины следующей — ширина колонки. */}
                            {c.card != null && c.next != null && (
                                <svg data-cards-line aria-hidden="true" viewBox="0 0 100 100" preserveAspectRatio="none"
                                    className="pointer-events-none absolute inset-y-0 left-1/2 z-[1] size-full overflow-visible">
                                    <line x1={0} y1={100 - lvl(c.card)} x2={100} y2={100 - lvl(c.next)} stroke="var(--sf-kind-ozh)"
                                        strokeWidth={1.8} vectorEffect="non-scaling-stroke" />
                                </svg>
                            )}
                            {c.card != null && <span data-cards className="absolute left-1/2 z-[1] size-1.5 -translate-x-1/2 translate-y-1/2 rounded-full bg-sf-kind-ozh"
                                style={{ bottom: pct(c.card) }} />}
                            {c.card != null && on && <span className="absolute right-[calc(50%+6px)] z-[1] whitespace-nowrap text-sf-caption tabular-nums text-sf-kind-ozh"
                                style={{ bottom: `calc(${pct(c.card)} + 4px)` }}>{fmtNum(c.card)}</span>}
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

function BarsLegend({ cards }: { cards: boolean }) {
    return (
        <div className="mt-2 flex flex-wrap gap-x-3.5 gap-y-1 text-sf-label text-sf-muted">
            <span className="flex items-center gap-1.5"><Swatch className="size-3 rounded-[3px] bg-sf-accent" />ушло</span>
            <span className="flex items-center gap-1.5"><Swatch className="size-3 rounded-[3px] border-[1.2px] border-dashed border-sf-ink" />по плану</span>
            <span className="flex items-center gap-1.5"><Swatch className="size-[9px] rounded-full border-2 border-sf-accent" />пришло</span>
            {cards && <span className="flex items-center gap-1.5"><Swatch className="h-0.5 w-3.5 bg-sf-kind-ozh" />на картах на конец месяца</span>}
            <span className="hidden lg:inline">нажми на месяц — его итоги</span>
        </div>
    );
}

/**
 * «Куплено частями» (решение 72): подпись сервера — «Куплено в кредит»; его правка — вместе с сервером в PR 3 решения 73
 * (владелец 01.12), тогда фронт вернётся к подписи сервера.
 */
const CREDIT_ROW = 'Куплено частями';

/**
 * Строка таблицы (п. 18): запись крупно, план мелко; доход — цветом дохода. «В среднем» (П8.2, п. 4.3) — последней
 * колонкой, фоном плашки, без плана; у «Куплено частями» — прочерк: разовая покупка в среднем не говорит, сколько уходит.
 * Строка категории — кнопка её листа по месяцам (п. 4.4).
 */
function MonthsRow({ row, months, past, onOpen }: {
    row: MultiMonthRow; months: string[];
    /** Прошедшие месяцы окна; пусто — колонки «в среднем» нет. */
    past: string[];
    onOpen?: (row: MultiMonthRow) => void;
}) {
    const total = row.type !== 'CATEGORY';
    const isIncome = row.type === 'TOTAL_INCOME' || row.categoryType === 'INCOME';
    // Р4: «Доходы минус расходы» — обычным цветом. Цвет дохода — не оценка; красный минус и зелёный плюс у разницы
    // оценивали бы месяц (правило 12).
    const actualColor = isIncome ? 'font-medium text-sf-accent' : '';
    const values = new Map(row.values.map(v => [v.month, v]));
    const avg = row.type === 'TOTAL_CREDIT' ? null : average(row, past);
    return (
        <tr className={cn('border-b border-sf-rule', total && 'bg-sf-plate')}>
            <th scope="row" className={cn('sticky left-0 z-10 whitespace-nowrap py-1.5 pl-4 pr-2.5 text-left text-sf-control lg:pl-3.5',
                total ? 'bg-sf-plate font-semibold' : 'bg-sf-page font-normal')}>
                {total
                    ? row.type === 'TOTAL_CREDIT' ? CREDIT_ROW : row.label
                    : <button type="button" onClick={() => onOpen?.(row)} aria-haspopup="dialog"
                        className="rounded-[4px] text-left outline-none hover:underline focus-visible:outline focus-visible:outline-2 focus-visible:outline-sf-accent">
                        <span className="mr-1 text-sf-muted">└</span>{row.label}
                    </button>}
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
            {past.length > 0 && (
                <td data-avg className="whitespace-nowrap bg-sf-chip py-1.5 pl-2.5 pr-4 text-right align-top text-sf-control font-medium lg:pr-3.5">
                    {avg != null ? fmtNum(avg) : '—'}
                </td>
            )}
        </tr>
    );
}

/** Таблица под столбцами: на 390 открыта на последнем месяце, колонка статей стоит на месте; на 1440 — без прокрутки. */
export function MonthsTable({ report, selected, today, onOpen }: {
    report: MultiMonthReport; selected: string;
    /** Без «сегодня» — без колонки «в среднем»: прошедших месяцев не узнать. */
    today?: string;
    onOpen?: (row: MultiMonthRow) => void;
}) {
    const past = today ? pastMonths(report.months, today) : [];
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
                            {past.length > 0 && (
                                <th className="min-w-[72px] whitespace-nowrap bg-sf-chip py-1.5 pl-2.5 pr-4 text-right text-sf-label font-semibold lg:pr-3.5">в среднем</th>
                            )}
                        </tr>
                    </thead>
                    <tbody>
                        {report.rows.map((row, i) => <MonthsRow key={i} row={row} months={report.months} past={past} onOpen={onOpen} />)}
                    </tbody>
                </table>
            </div>
            <p className="pt-1.5 text-sf-label text-sf-muted lg:px-3.5">
                {past.length > 0
                    ? 'В клетке — записано, под ним — по плану; «в среднем» — за месяцы окна. Нажми на категорию — она по месяцам.'
                    : 'В клетке — записано, под ним — по плану. Нажми на категорию — она по месяцам.'}
            </p>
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

/**
 * Три фразы окна (П8.2, п. 4.1; правило 8) — о прошедших месяцах: идущий не кончился, месяцев до первой строки в отчёте
 * нет. Прошедших нет — плашки нет.
 */
export function WindowPlate({ report, today, cards }: { report: MultiMonthReport; today: string; cards: Map<string, number> }) {
    const past = pastMonths(report.months, today);
    const avg = windowAverages(report, past);
    if (!avg) return null;
    const phrases = [extremesPhrase(report, past, today), cardsPhrase(report.months, cards, today)].filter((p): p is Phrase => p != null);
    const b = (v: number) => <b className="font-semibold">{fmtAmount(v)}</b>;
    return (
        <Plate className="mt-3 flex flex-col gap-0.5 lg:px-[18px]">
            <h2 className="flex min-h-[26px] items-center text-sf-button font-semibold">{windowPlateTitle(report.months, today)}</h2>
            <p className="text-sf-body leading-[1.5]">
                В месяц в среднем пришло {b(avg.income)}{avg.saved != null ? ', ушло ' : ' и ушло '}{b(avg.out)}
                {avg.saved != null && <>, отложено {b(avg.saved)}</>}.
            </p>
            {phrases.map(p => (
                <p key={p.lead} className="text-sf-body leading-[1.5]">{p.lead}{p.rest && <span className="text-sf-muted">{p.rest}</span>}</p>
            ))}
        </Plate>
    );
}

/** Столбцы листа — цветом вида категории, как её кружок (решение 32). */
const KIND_FILL = { bron: 'var(--sf-kind-bron)', ozh: 'var(--sf-kind-ozh)', hot: 'var(--sf-kind-hot)' } as const;

/** «ожидание», «бронь», «хотелка» — как шапка листа «Итогов» (sheetHead); у дохода — «доход». */
const kindWord = (row: MultiMonthRow, category: Category | undefined) =>
    row.categoryType === 'INCOME' ? 'доход' : category ? PRIORITY_DOT_CONFIG[category.priority].name.toLowerCase() : null;

/**
 * Лист категории по месяцам (П8.2, п. 4.4; доски P8-P2, P8-X2): на 390 — снизу, на 1440 — окном посередине. Фраза
 * средних, столбцы записанного с линией «по плану» (средний план прошедших месяцев — то же число, что во фразе), месяцы
 * свежими сверху — нажатие ведёт в «Итоги» месяца с листом категории, «Открыть в журнале». Подсказка к плану — та же
 * строка и тот же лист P8-S1, что в «Итогах» (components/analytics/PlanHints), с линией «обычно ~» в столбцах.
 */
export function CategoryMonthsSheet({ row, report, selected, today, category, hint, onPut, onClose }: {
    row: MultiMonthRow; report: MultiMonthReport; selected: string; today: string;
    /** Из списка категорий: отчёт отдаёт только имя, а id нужен журналу, вид — подписи. */
    category: Category | undefined;
    hint?: PlanHint | null;
    onPut?: (hint: PlanHint) => void;
    onClose: () => void;
}) {
    const past = pastMonths(report.months, today);
    const phrase = categoryPhrase(row, past, today);
    const plan = average(row, past, 'planned') ?? 0;
    const current = today.slice(0, 7);
    const span = report.months.length > 1
        ? `${monthWord(report.months[0], current)} — ${monthWord(report.months[report.months.length - 1], current)}`
        : monthWord(report.months[0], current);
    const word = kindWord(row, category);
    const values = new Map(row.values.map(v => [v.month, v]));
    const bars = report.months.map(m => ({ m, actual: monthState(m, today) === 'ahead' ? null : values.get(m)?.actual ?? null }));
    const usual = hint ? roundUsual(hint.usual.avg) : 0;
    const usualText = hint ? usualLabel(hint.usual, today, report.months) : '';
    const max = Math.max(1, plan, usual, ...bars.map(b => b.actual ?? 0));
    const pct = (v: number) => `${(Math.max(0, v) / max) * 100}%`;
    const fill = row.categoryType === 'INCOME' ? 'var(--sf-accent)' : KIND_FILL[kindOf(category?.priority ?? 'MEDIUM')];
    const rows = categoryMonths(row, past);
    return (
        <FormSheet label={row.label} onClose={onClose} focusSheet>
            <div className="pr-8">
                <div className="text-[20px] font-semibold leading-tight">{row.label}</div>
                <div className="text-sf-note text-sf-muted">{word ? `${word} · ${span}` : span}</div>
            </div>
            {phrase && (
                <p className="px-1 text-sf-body leading-[1.5]">
                    В месяц в среднем <b className="font-semibold">{fmtAmount(phrase.avg)}</b><span className="text-sf-muted">{phrase.rest}</span>
                </p>
            )}
            {/* С подсказкой подпись «обычно ~» — над своей линией: ей нужно место над столбцами. */}
            <div className={cn('px-1', hint && 'pt-3')}>
                <div className="relative flex h-[150px] border-b border-sf-rule"
                    role="img" aria-label={`${row.label} по месяцам: ${bars.filter(b => b.actual != null).map(b => `${monthLabel(b.m)} — ${fmtNum(b.actual!)}`).join(', ')}${hint ? `; ${usualText}` : ''}`}>
                    {plan > 0 && (
                        <span data-plan className="absolute inset-x-0 z-[1] border-t-[1.3px] border-dashed border-[color:color-mix(in_srgb,var(--sf-ink)_55%,transparent)]" style={{ bottom: pct(plan) }}>
                            <span className="absolute right-0 top-0.5 text-sf-caption text-sf-muted">по плану {fmtNum(plan)}</span>
                        </span>
                    )}
                    {hint && (
                        <span data-usual className="absolute inset-x-0 z-[1] border-t-[1.5px] border-sf-kind-ozh" style={{ bottom: pct(usual) }}>
                            <span className="absolute bottom-0.5 left-0 whitespace-nowrap text-sf-caption text-sf-kind-ozh">{usualText}</span>
                        </span>
                    )}
                    {bars.map(b => (
                        <span key={b.m} className="relative min-w-0 flex-1">
                            {b.actual != null && <span data-bar className="absolute bottom-0 left-1/2 w-7 max-w-[70%] -translate-x-1/2 rounded-[5px]"
                                style={{ height: pct(b.actual), background: `color-mix(in srgb, ${fill} ${b.m === selected ? 60 : 35}%, var(--sf-page))` }} />}
                        </span>
                    ))}
                </div>
                <div aria-hidden="true" className="flex pt-1">
                    {bars.map(b => <span key={b.m} className={cn('min-w-0 flex-1 text-center text-sf-caption', b.m === selected ? 'text-sf-ink' : 'text-sf-muted')}>{shortMonth(b.m)}</span>)}
                </div>
            </div>
            {hint && (
                <div className="rounded-[18px] border border-sf-rule px-3.5">
                    <HintRow hint={hint} onPut={() => onPut?.(hint)} />
                </div>
            )}
            {rows.length > 0 && (
                <div className="flex flex-col">
                    {rows.map(r => (
                        <Link key={r.month} to={monthLink(r.month, row.label)}
                            className="flex min-h-12 items-center justify-between gap-2.5 border-b border-sf-rule px-1 py-1.5 outline-none focus-visible:bg-sf-accent-soft">
                            <span className="flex min-w-0 flex-col">
                                <span className="text-sf-body">{monthWord(r.month, current).replace(/^./, c => c.toUpperCase())}</span>
                                <span className="text-sf-label text-sf-muted">{r.planned > 0 ? `по плану ${fmtNum(r.planned)}` : 'без плана'}</span>
                            </span>
                            <span className="flex shrink-0 items-center gap-1 whitespace-nowrap text-sf-body tabular-nums">
                                {fmtAmount(r.actual)}<ChevronRight size={16} strokeWidth={2} aria-hidden="true" />
                            </span>
                        </Link>
                    ))}
                </div>
            )}
            {category && (
                <Link to={journalLink(category.id, selected)} className={cn(buttonVariants({ variant: 'soft' }), 'w-full gap-2')}>
                    <List size={18} strokeWidth={1.8} aria-hidden="true" />Открыть в журнале
                </Link>
            )}
        </FormSheet>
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
    // «На картах» по месяцам (П8.2, п. 4.2) — тоже вместе со своим окном.
    const [cardsLoaded, setCardsLoaded] = useState<{ window: string; byMonth: Map<string, number> } | null>(null);
    const [categories, setCategories] = useState<Category[]>([]);
    const [opened, setOpened] = useState<{ label: string; type: MultiMonthRow['categoryType'] } | null>(null);
    // Подсказка к плану (П8.1) — та же, что в «Итогах», и закрыта там же. Читается с экраном и после записи, а не с листом:
    // иначе лист рисуется без неё, а потом подсказка встаёт и сдвигает месяцы под пальцем; не прочлась — её нет, как в «Итогах».
    const [plan, setPlan] = useState<(PlanHintsData & { settings: HintsSettings | null }) | null>(null);
    const [putting, setPutting] = useState<PlanHint | null>(null);
    const today = todayIso(now);

    useEffect(() => {
        let live = true;
        fetchMultiMonthReport(startDate, endDate).then(
            r => { if (live) { setLoaded({ window: window_, report: r }); setFailed(null); } },
            () => { if (live) setFailed(window_); });
        // Траектория — по сегодня: точка идущего месяца — сегодня, а не его конец. Не загрузилась — экран без линии и
        // без третьей фразы, остальное на месте.
        const day = todayIso(new Date());
        const to = endDate < day ? endDate : day;
        if (startDate <= to) {
            fetchCapitalTrajectory(startDate, to).then(
                t => { if (live) setCardsLoaded({ window: window_, byMonth: cardsByMonth(t.points, day) }); }, () => {});
        }
        return () => { live = false; };
    }, [startDate, endDate, window_, refreshSignal, again]);

    useEffect(() => {
        fetchCategories().then(setCategories, () => {});
    }, []);

    useEffect(() => {
        let live = true;
        Promise.all([loadPlanHints(today), loadHints().catch(() => null)]).then(
            ([data, settings]) => { if (live) setPlan({ ...data, settings }); }, () => { if (live) setPlan(null); });
        return () => { live = false; };
    }, [today, refreshSignal, again]);

    useEffect(() => {
        const reload = () => setAgain(n => n + 1);
        window.addEventListener(CHANGED, reload);
        return () => window.removeEventListener(CHANGED, reload);
    }, []);

    const report = loaded?.window === window_ ? loaded.report : null;
    const cards = cardsLoaded?.window === window_ ? cardsLoaded.byMonth : new Map<string, number>();

    const view = monthsView(period, manual);
    const selected = ym(year, month);
    const before = report && firstMonthInside(report.months, startDate);
    const periodLabel = PERIODS.find(p => p.value === period)!.label;
    const line = report ? cardsLine(report.months, cards) : [];
    // Лист — по имени и типу: после записи отчёт перечитан, строка — новым объектом, а лист остаётся открытым.
    const openRow = opened && report?.rows.find(r => r.type === 'CATEGORY' && r.label === opened.label && r.categoryType === opened.type);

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
            {report && report.months.length > 0 && <WindowPlate report={report} today={today} cards={cards} />}
            {report && report.months.length > 0 && (view === 'bars'
                ? <>
                    <Bars report={report} selected={selected} cards={line} />
                    <BarsLegend cards={line.some(v => v != null)} />
                    {before && <p className="mt-1.5 text-sf-label text-sf-muted">{periodLabel} — с {before}: раньше записей нет, пустых месяцев не рисуем.</p>}
                    <MonthsTable report={report} selected={selected} today={today}
                        onOpen={r => setOpened({ label: r.label, type: r.categoryType })} />
                </>
                : <YearCells report={report} selected={selected} today={today} before={before} />)}
            {report && openRow && (
                <CategoryMonthsSheet row={openRow} report={report} selected={selected} today={today}
                    category={categories.find(c => c.name === openRow.label && c.type === openRow.categoryType)}
                    hint={sheetHint(plan, openRow)} onPut={setPutting} onClose={() => setOpened(null)} />
            )}
            {putting && plan && <PutSheet hint={putting} ahead={plan.ahead} today={today} onClose={() => setPutting(null)} />}
        </div>
    );
}
