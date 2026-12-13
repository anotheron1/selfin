import { useState } from 'react';
import { ChevronDown, ChevronUp } from 'lucide-react';
import { cn } from '@/lib/utils';
import { fmtDayShort, fmtRub } from '../../lib/format';
import {
    buildLongChart, buildLongMonths, type LongChartModel, type LongChartSize, type LongMonthDayRow, type LongMonthSummary,
} from '../../lib/longHorizon';
import type { PocketResponse } from '../../types/api';

/**
 * Компактная кривая остатка со шкалой в рублях для 3 и 6 месяцев (вариант В, механика принята 03.12).
 * Рисуется прямо в небе «Сегодня» токенами `--sf-*` без постороннего декора. Любой день на кривой
 * открывает штатный `DaySheet`.
 */
export function LongHorizonChart({ data, size, model, selectedDate, onDay }: {
    data: PocketResponse;
    size: LongChartSize;
    /** Уже построенная модель `buildLongChart(data, size)` — чтобы не строить её повторно. */
    model?: LongChartModel;
    selectedDate?: string | null;
    onDay?: (date: string) => void;
}) {
    const m = model ?? buildLongChart(data, size);
    const f = m.frame;
    if (m.points.length === 0) return null;

    const waterId = `sf-long-water-${size}`;
    const selected = selectedDate ? m.points.find(pt => pt.date === selectedDate) : undefined;
    const aria = `Остаток по дням на срок до ${fmtDayShort(data.horizon.endDate)}`
        + (m.low ? `, самый низкий — ${fmtRub(m.low.balance)}, ${fmtDayShort(m.low.date)}` : '')
        + (m.end ? `, на конец срока — ${fmtRub(m.end.balance)}` : '');

    return (
        <svg viewBox={`0 0 ${m.w} ${m.h}`} className="block h-auto w-full" role="img" aria-label={aria} data-view="long-chart">
            <defs>
                <linearGradient id={waterId} x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0" stopColor="var(--sf-water)" stopOpacity=".42" />
                    <stop offset="1" stopColor="var(--sf-water-deep)" stopOpacity=".62" />
                </linearGradient>
            </defs>

            {/* Опорная рублёвая сетка */}
            {m.ticks.map(t => (
                <g key={t.value} data-rub-tick={t.value}>
                    <line x1={f.padL} y1={t.y} x2={m.w - f.padR} y2={t.y}
                        stroke={t.value === 0 ? 'var(--sf-muted)' : 'var(--sf-rule)'}
                        strokeOpacity={t.value === 0 ? '.55' : '.85'}
                        strokeWidth={t.value === 0 ? '1.1' : '1'}
                        strokeDasharray={t.value === 0 ? undefined : '3 3'} />
                    <text x={f.padL - 6} y={t.y + 3.5} textAnchor="end" fontSize={size === 'wide' ? 11 : 10}
                        fill="var(--sf-muted)" className="tabular-nums">{t.label}</text>
                </g>
            ))}

            {/* Границы месяцев */}
            {m.monthTicks.map(mt => (
                <g key={mt.date}>
                    <line x1={mt.x} y1={f.padT} x2={mt.x} y2={m.h - f.padB} stroke="var(--sf-rule)" strokeOpacity=".55" />
                    {mt.showLabel && (
                        <text x={mt.x + 3} y={m.h - 6} fontSize={size === 'wide' ? 11 : 10} fill="var(--sf-muted)">{mt.label}</text>
                    )}
                </g>
            ))}

            {/* Туман ниже НЗ и вода ниже нуля */}
            {m.mistY !== null && m.mistY < m.zeroY && (
                <rect x={f.padL} y={m.mistY} width={m.w - f.padL - f.padR} height={m.zeroY - m.mistY}
                    fill="var(--sf-mist)" data-layer="mist" />
            )}
            {m.water && (
                <rect x={f.padL} y={m.zeroY} width={m.w - f.padL - f.padR} height={Math.max(m.h - f.padB - m.zeroY, 0)}
                    fill={`url(#${waterId})`} data-layer="water" />
            )}

            {/* Площадь и кривая остатка */}
            <path d={m.areaPath} fill="var(--sf-slope)" fillOpacity=".28" />
            <path d={m.linePath} fill="none" stroke="var(--sf-usual)" strokeWidth="2" strokeLinejoin="round" strokeLinecap="round" />
            {m.usualLinePath && (
                <path d={m.usualLinePath} fill="none" stroke="var(--sf-usual)" strokeWidth="1.4"
                    strokeDasharray="4 3" strokeOpacity=".78" data-layer="usual" />
            )}

            {/* Выбранный день */}
            {selected && (
                <g data-layer="selected">
                    <line x1={selected.x} y1={f.padT} x2={selected.x} y2={m.h - f.padB}
                        stroke="var(--sf-ink)" strokeWidth="1.2" strokeDasharray="3 3" />
                    <circle cx={selected.x} cy={selected.y} r={f.lowR} fill="var(--sf-page)" stroke="var(--sf-ink)" strokeWidth="2" />
                </g>
            )}

            {/* Точки: сегодня, самый низкий остаток, конец срока */}
            {m.today && (
                <circle cx={m.today.x} cy={m.today.y} r={m.today.r} fill="var(--sf-dot)" stroke="var(--sf-dot-rim)" strokeWidth="1.8" />
            )}
            {m.end && (
                <g data-layer="horizon-end">
                    <circle cx={m.end.x} cy={m.end.y} r={f.dotR + 0.5} fill="var(--sf-accent)" stroke="var(--sf-page)" strokeWidth="1.8" />
                    <text x={m.end.labelX} y={m.end.labelY} textAnchor={m.end.anchor}
                        fontSize={size === 'wide' ? 11 : 10} fontWeight="600" fill="var(--sf-accent)"
                        stroke="var(--sf-sky-bottom)" strokeWidth="3.5" strokeLinejoin="round"
                        style={{ paintOrder: 'stroke' }}>{m.end.label}</text>
                </g>
            )}
            {m.low && (
                <g data-layer="low">
                    <circle cx={m.low.x} cy={m.low.y} r={f.lowR} fill="var(--sf-ring)" stroke="var(--sf-ring-rim)" strokeWidth="2" />
                    <text x={m.low.labelX} y={m.low.labelY} textAnchor={m.low.anchor}
                        fontSize={size === 'wide' ? 11 : 10} fontWeight="600" fill="var(--sf-ink)"
                        stroke="var(--sf-sky-bottom)" strokeWidth="3.5" strokeLinejoin="round"
                        style={{ paintOrder: 'stroke' }}>{m.low.label}</text>
                </g>
            )}

            {/* Кликабельные полосы на каждый день срока (включая пустые дни) */}
            {onDay && m.points.map((pt, i) => {
                const prev = m.points[i - 1]?.x ?? f.padL;
                const next = m.points[i + 1]?.x ?? (m.w - f.padR);
                const left = i === 0 ? f.padL : (prev + pt.x) / 2;
                const right = i === m.points.length - 1 ? m.w - f.padR : (pt.x + next) / 2;
                return (
                    <rect key={pt.date} x={left} y="0" width={Math.max(right - left, 1)} height={m.h} fill="transparent"
                        role="button" tabIndex={-1} aria-label={`${fmtDayShort(pt.date)} · ${fmtRub(pt.balance)}`}
                        onClick={() => onDay(pt.date)} style={{ cursor: 'pointer' }} />
                );
            })}
        </svg>
    );
}

function dayTag(d: LongMonthDayRow): string | null {
    if (d.isGlobalMin) return 'самый низкий';
    if (d.isHorizonEnd) return 'конец срока';
    if (d.isToday) return 'сегодня';
    if (d.isMonthMin) return 'мин месяца';
    return null;
}

function monthFlowLine(m: LongMonthSummary): string {
    const scope = m.rangeLabel ? `За ${m.rangeLabel}` : 'За месяц';
    const parts: string[] = [];
    if (m.totalIncome > 0) parts.push(`+${fmtRub(m.totalIncome)}`);
    if (m.totalExpense > 0) parts.push(fmtRub(-m.totalExpense));
    return parts.length > 0 ? `${scope} по плану: ${parts.join(' · ')}` : `${scope} плановых движений нет`;
}

function MonthCard({ month, open, onToggle, selectedDate, onDay }: {
    month: LongMonthSummary;
    open: boolean;
    onToggle: () => void;
    selectedDate?: string | null;
    onDay?: (date: string) => void;
}) {
    const [showAllDays, setShowAllDays] = useState(false);

    return (
        <div className="overflow-hidden rounded-sf-plate border border-sf-rule bg-sf-page font-sf text-sf-ink"
            data-month-card={month.key}>
            <button type="button" aria-expanded={open} onClick={onToggle}
                className="flex min-h-[58px] w-full items-center gap-2 px-3 py-2.5 text-left transition-colors hover:bg-sf-plate/50 lg:gap-2.5 lg:px-3.5">
                <svg viewBox="0 0 52 22" className="h-[22px] w-10 shrink-0 lg:w-[52px]" aria-hidden="true">
                    {month.sparkZeroY !== null && (
                        <line x1="0" y1={month.sparkZeroY} x2="52" y2={month.sparkZeroY}
                            stroke="var(--sf-water-deep)" strokeWidth="1" strokeDasharray="2 2" />
                    )}
                    <path d={month.sparkPath} fill="none"
                        stroke={month.hasWater ? 'var(--sf-water-deep)' : 'var(--sf-usual)'}
                        strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
                </svg>

                {/* На 390 в приоритете: месяц, минимум и остаток к концу; приход/расход — внутри раскрытия. */}
                <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                    <span className="flex items-baseline gap-1.5">
                        <span className="truncate text-sf-body font-semibold">{month.title}</span>
                        {month.rangeLabel && (
                            <span className="shrink-0 text-sf-caption text-sf-muted">{month.rangeLabel}</span>
                        )}
                    </span>
                    <span className="flex items-center gap-1 text-sf-label text-sf-muted tabular-nums">
                        <span className={cn('whitespace-nowrap', month.hasWater && 'rounded-sf-pill bg-[color:color-mix(in_srgb,var(--sf-water)_26%,transparent)] px-1.5 py-px font-medium text-sf-ink')}>
                            мин {fmtRub(month.minBalance)}
                        </span>
                        <span className="truncate">({month.minDateLabel})</span>
                    </span>
                </span>

                <span className="flex shrink-0 flex-col items-end text-right tabular-nums">
                    <span className="text-sf-caption text-sf-muted">к {month.endDateLabel}</span>
                    <span className="text-sf-control font-medium text-sf-ink">{fmtRub(month.endBalance)}</span>
                </span>

                <span className="shrink-0 text-sf-muted" aria-hidden="true">
                    {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
                </span>
            </button>

            {open && (
                <div className="border-t border-sf-rule bg-sf-plate/40 px-3.5 pb-3 pt-2" data-month-body={month.key}>
                    <div className="mb-2 text-sf-label text-sf-muted tabular-nums" data-month-flows>
                        {monthFlowLine(month)}
                    </div>

                    <div className="flex flex-col gap-1.5">
                        {month.keyDays.map(d => {
                            const tag = dayTag(d);
                            const isSelected = selectedDate === d.date;
                            return (
                                <button key={d.date} type="button" onClick={() => onDay?.(d.date)}
                                    data-month-day={d.date}
                                    className={cn(
                                        'flex min-h-[44px] w-full items-center justify-between gap-3 rounded-sf-field border bg-sf-page px-3 py-2 text-left transition-colors hover:border-sf-accent',
                                        isSelected ? 'border-sf-accent' : 'border-sf-rule/80',
                                    )}>
                                    <span className="flex min-w-0 flex-1 flex-col">
                                        <span className="truncate text-sf-control font-medium text-sf-ink">{d.summary}</span>
                                        <span className="flex items-center gap-1.5 text-sf-label text-sf-muted">
                                            <span>{d.dateLabel}</span>
                                            {tag && <span>· {tag}</span>}
                                        </span>
                                    </span>
                                    <span className="flex shrink-0 flex-col items-end text-right tabular-nums">
                                        {d.flow && <span className="text-sf-control font-medium text-sf-ink">{d.flow}</span>}
                                        <span className={cn('text-sf-label', d.isWater ? 'font-medium text-sf-ink' : 'text-sf-muted')}>
                                            остаток {d.balanceText}
                                        </span>
                                    </span>
                                </button>
                            );
                        })}
                    </div>

                    {month.allDays.length > month.keyDays.length && (
                        <div className="mt-2.5">
                            <button type="button" aria-expanded={showAllDays} onClick={() => setShowAllDays(v => !v)}
                                className="flex min-h-[36px] items-center gap-1 text-sf-label font-medium text-sf-accent hover:underline">
                                <span>{showAllDays ? 'Скрыть все дни' : `Все дни месяца (${month.allDays.length})`}</span>
                                {showAllDays ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
                            </button>
                            {showAllDays && (
                                <div className="mt-1.5 grid grid-cols-7 gap-1" data-all-days={month.key}>
                                    {month.allDays.map(d => (
                                        <button key={d.date} type="button" onClick={() => onDay?.(d.date)}
                                            aria-label={`${fmtDayShort(d.date)} · ${fmtRub(d.balance)}`}
                                            className={cn(
                                                'relative flex h-9 flex-col items-center justify-center rounded-sf-box border text-sf-label tabular-nums transition-colors hover:border-sf-accent',
                                                selectedDate === d.date ? 'border-sf-accent bg-sf-accent-soft font-semibold' : 'border-sf-rule bg-sf-page',
                                                d.isWater && 'bg-[color:color-mix(in_srgb,var(--sf-water)_26%,transparent)]',
                                                d.isToday && 'ring-1 ring-sf-ink',
                                            )}>
                                            <span>{d.dayNum}</span>
                                            {d.hasEvents && <span aria-hidden="true" className="h-1 w-1 rounded-full bg-sf-accent" />}
                                        </button>
                                    ))}
                                </div>
                            )}
                        </div>
                    )}
                </div>
            )}
        </div>
    );
}

/**
 * Раскрывающиеся месяцы под календарём «Сегодня» при `view === 'months'`.
 * На 390 — одна колонка; на 1440 — сетка в две колонки в ритме `WhyPlate` ниже.
 */
export function LongHorizonMonths({ data, selectedDate, onDay, initialOpenMonth }: {
    data: PocketResponse;
    selectedDate?: string | null;
    onDay?: (date: string) => void;
    /** Для тестов и контролируемого показа. */
    initialOpenMonth?: string | null;
}) {
    const months = buildLongMonths(data);
    const [openKey, setOpenKey] = useState<string | null>(initialOpenMonth ?? null);
    if (months.length === 0) return null;

    return (
        <div className="mt-3 grid grid-cols-1 gap-2 lg:grid-cols-2 lg:items-start lg:gap-3" data-view="long-months">
            {months.map(m => (
                <MonthCard key={m.key} month={m} open={openKey === m.key}
                    onToggle={() => setOpenKey(cur => (cur === m.key ? null : m.key))}
                    selectedDate={selectedDate} onDay={onDay} />
            ))}
        </div>
    );
}
