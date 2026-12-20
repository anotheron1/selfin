import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { ChevronRight } from 'lucide-react';
import { Button, buttonVariants, Plate } from '@/ds';
import { cn } from '@/lib/utils';
import {
    fetchAccounts, fetchAnalyticsReport, fetchCheckpoints, fetchDashboard, fetchEventMonths, fetchEvents, fetchFunds, fetchMultiMonthReport,
} from '../api';
import { CHANGED } from '../api/client';
import CategorySheet, { DayChart } from '../components/analytics/CategorySheet';
import { loadPlanHints, PlanHintsPlate, PutSheet, type PlanHintsData } from '../components/analytics/PlanHints';
import QuickAddModal from '../components/Fab';
import MonthPicker from '../components/journal/MonthPicker';
import { DayHint } from '../components/today/HintBubble';
import { todayIso } from '../lib/factDate';
import { fmtAmount, fmtDayShort, fmtNum } from '../lib/format';
import { firstTotals, loadHints, saveHints, TOTALS_HINT, TOTALS_ROW_HINT, type HintId } from '../lib/hints';
import { journalLink } from '../lib/journalSearch';
import { monthParam, monthState, ym, type MonthState } from '../lib/months';
import {
    aheadOfPlan, beyondCredit, beyondSaved, bookingsAhead, categoryWeeks, dayPoints, diffWord, endPhrase, inOutBars,
    incomeAhead, kindOf, kindStrips, largest, monthBalances, monthTotals, namePairs, recordNames, sheetHead, sheetKind,
    summaryPhrases, totalsEmpty, totalsRows, type KindKey, type Phrase, type Totals, type TotalsRow,
} from '../lib/monthTotals';
import { addMonth, closePlanHints, planHintsClosed, usualNote, type PlanHint } from '../lib/planHints';
import type {
    Account, AnalyticsReport, BalanceCheckpoint, CategoryProgressBar, FinancialEvent, HintsSettings, MultiMonthReport, TargetFund,
} from '../types/api';

/**
 * «Итоги месяца» — вторая вкладка «Журнала» (срез 5, пп. 5–14; решения 66, 67, 70, 71; доски S5-B1, S5-W1, S5-W3, S5-W4,
 * S5-E2, S5-X1). Открыт сразу, без «посмотреть»: открытая вкладка — уже запрос (решение 7, уточнение запрета 2 от 30.11).
 * Месяц — из адреса (`?month=2026-10`, нажатие на месяц «По месяцам»), иначе текущий; `?category=` — сразу её лист.
 * Счёт — lib/monthTotals; здесь — вид. На 1440 — две колонки, итоги один раз, в «Чем кончился».
 */

const IN = ['январе', 'феврале', 'марте', 'апреле', 'мае', 'июне', 'июле', 'августе', 'сентябре', 'октябре', 'ноябре', 'декабре'];
const TO = ['январю', 'февралю', 'марту', 'апрелю', 'маю', 'июню', 'июлю', 'августу', 'сентябрю', 'октябрю', 'ноябрю', 'декабрю'];

/** Метка вида у строки и в полосах — цвет кружка журнала (решение 41): говорит, что за строка, а не хорошо ли (правило 12). */
const FILL: Record<KindKey, string> = {
    bron: 'color-mix(in srgb, var(--sf-kind-bron) 62%, var(--sf-page))',
    ozh: 'color-mix(in srgb, var(--sf-kind-ozh) 45%, var(--sf-page))',
    hot: 'color-mix(in srgb, var(--sf-kind-hot) 40%, var(--sf-page))',
};
const LINE: Record<KindKey, string> = { bron: 'var(--sf-kind-bron)', ozh: 'var(--sf-kind-ozh)', hot: 'var(--sf-kind-hot)' };

type Sheet = { name: string; type: 'EXPENSE' | 'INCOME' } | 'days';

interface Loaded {
    month: string; report: AnalyticsReport; events: FinancialEvent[]; bars: CategoryProgressBar[];
    /** П8: отчёт по месяцам за три месяца до этого — «обычно ~» (3.3); не пришёл — «обычно» нет. */
    multi?: MultiMonthReport | null;
    /** П8: подсказки к плану — только у последнего прошедшего месяца (3.2). */
    plan?: PlanHintsData | null;
    /** П8: карты, их обновления и копилки — «Остатки — из банка» (3.5). */
    cards?: { accounts: Account[]; checkpoints: BalanceCheckpoint[]; funds: TargetFund[] } | null;
}

function Title({ children }: { children: React.ReactNode }) {
    return <h2 className="flex min-h-[26px] items-center text-sf-button font-semibold">{children}</h2>;
}

/** Фраза итога: «Пришло **81 000 ₽** — по плану 75 000», на 1440 — и разница (решение 71). */
function Say({ p }: { p: Phrase }) {
    const end = p.diff || !p.tail.endsWith('.') ? '.' : '';
    return (
        <p className="text-sf-body leading-[1.5]">
            {p.lead} <b className="font-semibold tabular-nums">{fmtAmount(p.amount)}</b>
            <span className="text-sf-muted">
                {p.tail && ` — ${p.tail}`}
                {p.diff && <span className="hidden lg:inline"> · {p.diff}</span>}{end}
            </span>
        </p>
    );
}

/** Строка «сумма — пояснение под ней» (решение 32): метка вида, имя, сумма; нажатие — лист. */
function Line({ mark, name, amount, note, bold, onClick, className }: {
    mark?: string; name: string; amount: string; note?: string; bold?: boolean; onClick?: () => void; className?: string;
}) {
    const inner = (
        <>
            <span aria-hidden="true" className="mt-[6px] size-2.5 shrink-0 rounded-[3px]" style={mark ? { background: mark } : undefined} />
            <span className="flex min-w-0 flex-1 flex-col">
                <span className={cn('flex items-baseline justify-between gap-3 text-sf-body', bold && 'font-semibold')}>
                    <span className="min-w-0">{name}</span>
                    <span className="shrink-0 whitespace-nowrap tabular-nums">{amount}</span>
                </span>
                {note && <span className="text-sf-label text-sf-muted">{note}</span>}
            </span>
        </>
    );
    const look = cn('flex w-full gap-2.5 py-2 text-left', className);
    return onClick ? <button type="button" onClick={onClick} className={look}>{inner}</button> : <div className={look}>{inner}</div>;
}

const rule = <div className="my-1.5 h-px bg-sf-rule" />;

/** «Куда ушло»: по плану — контуром, записано — заливкой, по виду (решение 66); на 1440 — без сумм (решение 71). */
function Strips({ s }: { s: ReturnType<typeof kindStrips> }) {
    const strip = (label: string, total: number, plan: boolean) => (
        <div className="flex flex-col gap-1">
            <span className="flex justify-between text-sf-label text-sf-muted">
                <span>{label}</span><span className="tabular-nums lg:hidden">{fmtAmount(total)}</span>
            </span>
            <span aria-hidden="true" className="flex h-3.5 gap-0.5">
                {s.kinds.filter(k => (plan ? k.planPct : k.factPct) > 0).map(k => (
                    <span key={k.kind} className="h-full rounded-[5px]" style={{
                        flex: `0 0 calc(${plan ? k.planPct : k.factPct}% - 2px)`,
                        ...(plan ? { border: `1.5px dashed ${LINE[k.kind]}`, background: `color-mix(in srgb, ${FILL[k.kind]} 30%, transparent)` }
                            : { background: FILL[k.kind] }),
                    }} />
                ))}
            </span>
        </div>
    );
    return (
        <div className="my-1.5 flex flex-col gap-2">
            {strip('по плану', s.plan, true)}
            {strip('записано', s.fact, false)}
            <div className="flex flex-wrap gap-x-3.5 gap-y-1 text-sf-label">
                {s.kinds.map(k => (
                    <span key={k.kind} className="flex items-center gap-1.5">
                        <span aria-hidden="true" className="size-2.5 rounded-[3px]" style={{ background: FILL[k.kind] }} />
                        {k.word} {fmtNum(k.fact)}<span className="text-sf-muted">· план {fmtNum(k.plan)}</span>
                    </span>
                ))}
            </div>
        </div>
    );
}

/** Две полосы 1440 (решение 71): «пришло» и «ушло и отложено», черта — конец пришедшего. Числа — во фразах выше. */
function InOut({ t }: { t: Totals }) {
    const b = inOutBars(t);
    const label = 'flex h-4 items-center text-sf-label text-sf-muted';
    const spent = 'color-mix(in srgb, var(--sf-ink) 24%, var(--sf-plate))';
    return (
        <div aria-hidden="true" className="mt-3.5 hidden grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-2 lg:grid">
            <span className={label}>пришло</span>
            <div className="relative h-4"><span className="absolute inset-y-0 left-0 rounded-[5px] bg-sf-accent" style={{ width: `${b.income}%` }} /></div>
            <span className={label}>ушло и отложено</span>
            <div className="relative h-4">
                <span className="absolute inset-y-0 left-0 rounded-[5px]" style={{ width: `calc(${b.out}% - 1px)`, background: spent }} />
                {b.saved > 0 && <span className="absolute inset-y-0 rounded-[5px]" style={{
                    left: `calc(${b.out}% + 1px)`, width: `calc(${b.saved}% - 1px)`,
                    background: 'repeating-linear-gradient(135deg, color-mix(in srgb, var(--sf-accent) 55%, var(--sf-plate)) 0 3px, color-mix(in srgb, var(--sf-accent) 20%, var(--sf-plate)) 3px 6px)',
                }} />}
                <span className="absolute -top-[30px] h-[46px] border-l-[1.5px] border-dashed border-sf-ink opacity-50" style={{ left: `${b.income}%` }} />
            </div>
            <span />
            <span className="flex justify-between gap-3 text-sf-label text-sf-muted">
                <span className="flex gap-3.5">
                    <span className="flex items-center gap-1.5"><span className="size-2.5 rounded-[3px]" style={{ background: spent }} />ушло</span>
                    {b.saved > 0 && <span className="flex items-center gap-1.5"><span className="size-2.5 rounded-[3px] bg-[color-mix(in_srgb,var(--sf-accent)_45%,var(--sf-plate))]" />отложено</span>}
                </span>
                {b.over != null && <span>за чертой — {fmtNum(b.over)}</span>}
            </span>
        </div>
    );
}

/** Плашка «В плане на ноябрь» (S5-W4) — у пустого месяца: что уже стоит в плане, без записей (правило 5). */
function PlanPlate({ title, report, events, today }: { title: string; report: AnalyticsReport; events: FinancialEvent[]; today: string }) {
    const t = monthTotals(report);
    const phrases = summaryPhrases(t, 'ahead', { incomeAhead: incomeAhead(events, today), ahead: 0, bookings: '' });
    const rows = totalsRows(report, events, 'EXPENSE', 'ahead', today, []).filter(r => r.plan > 0);
    return (
        <div className="rounded-sf-plate border border-sf-rule px-4 py-3.5 lg:px-[18px]">
            <Title>{title}</Title>
            {phrases.map(p => <Say key={p.lead} p={p} />)}
            {rows.length > 0 && <div className="mt-2">
                {rows.map(r => <Line key={r.name} mark={FILL[kindOf(r.priority)]} name={r.name} amount="—" note={r.note} />)}
            </div>}
        </div>
    );
}

type TotalsProps = {
    month: string;
    today: string;
    data: Omit<Loaded, 'month'>;
    hints: HintsSettings | null;
    onHints: (next: HintsSettings) => void;
    onGo: (month: string) => void;
    /** `?category=` — лист этой категории открыт сразу (клетка «Года» на «По месяцам»). */
    category: string | null;
    onCategoryClosed: () => void;
};

/**
 * Месяц прочитан — что на экране: пусто (п. 8) или итог, «Куда ушло», «Откуда пришло», «Кроме этого» и «… по дням».
 * Смена месяца пересоздаёт всё (`key`), открытый лист не переезжает в чужой месяц. Форма «Записать трату» — над экраном:
 * первая запись переводит его из «пусто» в итог, а форма со строкой «Отменить» должна остаться (ревью #258).
 */
export function TotalsBody(props: TotalsProps) {
    const [adding, setAdding] = useState(false);
    return (
        <>
            <TotalsView {...props} onAdd={() => setAdding(true)} />
            {adding && <QuickAddModal preset={{ type: 'EXPENSE' }} onClose={() => setAdding(false)} onSuccess={() => {}} />}
        </>
    );
}

function TotalsView({ month, today, data, hints, onHints, onGo, category, onCategoryClosed, onAdd }: TotalsProps & { onAdd: () => void }) {
    const [sheet, setSheet] = useState<Sheet | null>(() => (category ? { name: category, type: 'EXPENSE' } : null));
    const closeSheet = () => { setSheet(null); if (category) onCategoryClosed(); };
    const [putting, setPutting] = useState<PlanHint | null>(null);

    const [year, mon] = month.split('-').map(Number);
    const state: MonthState = monthState(month, today);
    const monthName = new Date(year, mon - 1, 1).toLocaleDateString('ru-RU', { month: 'long' });
    const Month = monthName[0].toUpperCase() + monthName.slice(1);
    const mon3 = fmtDayShort(`${month}-01`).split(' ')[1];
    const todayDay = state === 'now' ? Number(today.slice(8, 10)) : null;

    const { report, events, bars } = data;
    const recorded = events.some(e => e.factAmount != null);
    const empty = totalsEmpty({ month, today, firstRowDate: report.firstRowDate, recorded });
    const hasPlan = report.planFact.categories.some(c => c.planned > 0);
    const { cards } = data;
    const balances = cards && state !== 'ahead' ? monthBalances(cards.accounts, cards.checkpoints, cards.funds, month) : [];
    // Остатки карт — не записи: у месяца без записей (и раньше первой) обновления остатков тоже показываются.
    const balancesPlate = balances.length > 0 && (
        <div className="flex flex-col rounded-sf-plate border border-sf-rule px-4 py-3.5 lg:px-[18px]">
            <Title>Остатки {state === 'now' ? `с ${fmtDayShort(`${month}-01`)}` : `за ${monthName}`} — из банка</Title>
            <p className="text-sf-label text-sf-muted">как менялись остатки карт по обновлениям; траты по картам selfin не разносит</p>
            {balances.map(b => <Line key={b.name} name={b.name} amount={b.value} note={b.note} />)}
        </div>
    );

    if (empty === 'before') {
        const first = report.firstRowDate!;
        const firstMonth = first.slice(0, 7);
        return (
            <div className="mt-4 flex flex-col gap-3 lg:max-w-[700px]">
                <div className="flex flex-col items-start gap-2 rounded-sf-plate border border-sf-rule px-[18px] pb-4 pt-[18px]">
                    <Title>В {IN[mon - 1]} записей нет</Title>
                    <p className="text-sf-control leading-[1.45]">selfin считает с {fmtDayShort(first)} — с первой записи.</p>
                    <button type="button" onClick={() => onGo(firstMonth)} className={cn(buttonVariants({ variant: 'soft', size: 'm' }), 'gap-1.5')}>
                        <ChevronRight size={18} strokeWidth={2} aria-hidden="true" />К {TO[Number(firstMonth.slice(5)) - 1]}
                    </button>
                </div>
                {balancesPlate}
            </div>
        );
    }
    if (empty === 'none' || empty === 'new') {
        return (
            <div className="mt-3 flex flex-col gap-3 lg:max-w-[700px]">
                {empty === 'none'
                    ? <div className="rounded-sf-plate border border-sf-rule px-[18px] py-4"><Title>В {IN[mon - 1]} записей нет</Title></div>
                    : (
                        <Plate className="flex flex-col gap-1 lg:px-[18px]">
                            <Title>Здесь — итоги месяца</Title>
                            <p className="text-sf-control leading-[1.45]">
                                Сколько пришло и ушло и куда — рядом с планом. Например: «Продукты — 17 300 ₽, по плану 15 000».
                            </p>
                            <Button className="mb-1 mt-3 w-full" onClick={onAdd}>Записать трату</Button>
                        </Plate>
                    )}
                {hasPlan && <PlanPlate title={`В плане на ${monthName}`} report={report} events={events} today={today} />}
                {balancesPlate}
            </div>
        );
    }

    const totals = monthTotals(report);
    const phrases = summaryPhrases(totals, state, {
        incomeAhead: incomeAhead(events, today), ahead: aheadOfPlan(report), bookings: bookingsAhead(events, today),
    });
    const end = endPhrase(totals, state);
    const { multi, plan } = data;
    const usual = multi ? (name: string) => usualNote({ month, firstRowDate: report.firstRowDate, multi, category: name }) : undefined;
    const out = totalsRows(report, events, 'EXPENSE', state, today, bars, usual);
    // «План на ноябрь» (П8, 3.2): «Не сейчас» помнит бэк; выключатель «Скрыть все» на плашку не действует.
    const planned = plan && plan.month === month && hints != null && !planHintsClosed(hints, month) ? plan.hints : [];
    const nextName = new Date(year, mon, 1).toLocaleDateString('ru-RU', { month: 'long' });
    const big = largest(events);
    const income = totalsRows(report, events, 'INCOME', state, today, bars);
    const strips = kindStrips(report.priorityBreakdown);
    const saved = beyondSaved(events);
    const credit = beyondCredit(report.creditPurchases);
    const days = dayPoints(events, month, 'EXPENSE');
    const shown = firstTotals(recorded, hints);
    const bubble = (id: HintId, text: string, arrowClass: string, className: string) => (
        <DayHint id={id} shown={shown} settings={hints} onChange={onHints} text={text} arrow="up" arrowClass={arrowClass} className={className} />
    );
    const title = state === 'past' ? `Чем кончился ${monthName}` : state === 'now' ? `${Month} — месяц идёт` : `В плане на ${monthName}`;
    const totalNote = (p: { fact: number; plan: number }) => (p.plan > 0
        ? `по плану ${state === 'past' ? '' : 'на месяц '}${fmtNum(p.plan)}${state === 'past' ? ` · ${diffWord(p.fact, p.plan)}` : ''}`
        : 'без плана');
    const daysChart = <DayChart series={days} mon={mon3} today={todayDay} />;
    const rows = [...out, ...income];
    const picked = sheet && sheet !== 'days'
        ? rows.find(r => r.name === sheet.name && r.type === sheet.type) ?? rows.find(r => r.name === sheet.name)
        : undefined;

    return (
        <>
            <div className="mt-3 flex flex-col gap-3 lg:grid lg:grid-cols-[minmax(0,1fr)_440px] lg:items-start lg:gap-10">
                <div className="flex min-w-0 flex-col gap-3">
                    <div className="relative">
                        <Plate className="flex flex-col lg:px-[18px]">
                            <Title>{title}</Title>
                            <div className="mt-1 flex flex-col gap-0.5">{phrases.map(p => <Say key={p.lead} p={p} />)}</div>
                            {end && (
                                <p className="mt-1.5 text-sf-body leading-[1.5]">
                                    {end.before}{end.amount != null && <> <b className="font-semibold tabular-nums">{fmtAmount(end.amount)}</b> {end.after}</>}
                                </p>
                            )}
                            {state === 'past' && <InOut t={totals} />}
                        </Plate>
                        {bubble('totals', TOTALS_HINT, 'left-[60px]', 'left-2 right-2 top-full mt-2 lg:right-auto lg:w-[360px]')}
                    </div>
                    {planned.length > 0 && (
                        <PlanHintsPlate title={`План на ${nextName}`} hints={planned} onPut={setPutting}
                            onLater={() => onHints(closePlanHints(hints!, month))} />
                    )}
                    {out.length > 0 && (
                        <Plate className="flex flex-col lg:px-[18px]">
                            <Title>Куда ушло</Title>
                            {strips.kinds.length > 0 && <Strips s={strips} />}
                            {out.map((r, i) => (
                                <div key={r.name} className={cn(i === 0 && 'relative')}>
                                    <Line mark={FILL[kindOf(r.priority)]} name={r.name} amount={r.dash ? '—' : fmtAmount(r.fact)}
                                        note={r.note} onClick={() => setSheet({ name: r.name, type: 'EXPENSE' })} />
                                    {i === 0 && bubble('totals-row', TOTALS_ROW_HINT, 'left-10', 'left-0 right-0 top-full -mt-1 lg:right-auto lg:w-[340px]')}
                                </div>
                            ))}
                            {/* На 1440 итог — один раз, в «Чем кончился» (решение 71); на 390 «Ушло» открывает «… по дням». */}
                            <div className="lg:hidden">
                                {rule}
                                <Line name="Ушло" amount={fmtAmount(totals.out.fact)} note={totalNote(totals.out)} bold onClick={() => setSheet('days')} />
                            </div>
                        </Plate>
                    )}
                </div>
                <aside className="flex min-w-0 flex-col gap-3">
                    {income.length > 0 && (
                        <Plate className="flex flex-col lg:px-[18px]">
                            <Title>Откуда пришло</Title>
                            {income.map(r => (
                                <Line key={r.name} mark="var(--sf-accent)" name={r.name} amount={r.dash ? '—' : fmtAmount(r.fact)}
                                    note={r.note} onClick={() => setSheet({ name: r.name, type: 'INCOME' })} />
                            ))}
                            <div className="lg:hidden">
                                {rule}
                                <Line name="Пришло" amount={fmtAmount(totals.income.fact)} note={totalNote(totals.income)} bold />
                            </div>
                        </Plate>
                    )}
                    {big.length > 0 && (
                        <Plate className="flex flex-col lg:px-[18px]">
                            <Title>Крупное в {IN[mon - 1]} — кроме броней</Title>
                            {big.map(b => (
                                <Line key={b.id} mark={FILL[kindOf(b.priority)]} name={b.name} amount={fmtAmount(b.amount)}
                                    note={`${b.category} · ${fmtDayShort(b.date)}`} onClick={() => setSheet({ name: b.category, type: 'EXPENSE' })} />
                            ))}
                            <p className="mt-1 text-sf-label text-sf-muted">
                                Брони — в «Куда ушло».{report.creditPurchases.length > 0 && ' Покупки частями — в «Кроме этого».'}
                                {state === 'now' && <><br />пока — с {fmtDayShort(`${month}-01`)} по сегодня</>}
                            </p>
                        </Plate>
                    )}
                    {(saved || credit) && (
                        <div className="flex flex-col rounded-sf-plate border border-sf-rule px-4 py-3.5 lg:px-[18px]">
                            <Title>Кроме этого — в «Ушло» не входит</Title>
                            {saved && <Line name="Отложено в копилки" amount={fmtAmount(saved.total)} note={saved.note} />}
                            {credit && <Line name="Куплено частями" amount={fmtAmount(credit.total)} note={credit.note} />}
                        </div>
                    )}
                    {balancesPlate}
                    <Plate className="hidden flex-col gap-2.5 lg:flex lg:px-[18px]">
                        <div>
                            <Title>{Month} по дням</Title>
                            <p className="text-sf-label text-sf-muted">сколько ушло — нарастающим итогом, рядом план</p>
                        </div>
                        {daysChart}
                    </Plate>
                </aside>
            </div>
            {sheet === 'days' && (
                <CategorySheet title={`${Month} по дням`} sub="сколько ушло — нарастающим итогом, рядом план"
                    total={totals.out.fact} plan={totalNote(totals.out)} chart={daysChart} onClose={closeSheet} />
            )}
            {picked && <RowSheet row={picked} month={month} today={today} state={state} events={events} onClose={closeSheet} />}
            {putting && plan && <PutSheet hint={putting} ahead={plan.ahead} today={today} onClose={() => setPutting(null)} />}
        </>
    );
}

/** Лист нажатой категории: вид — недели у ожидания, пары по имени у остальных (пп. 12, 13). */
function RowSheet({ row: r, month, today, state, events, onClose }: {
    row: TotalsRow; month: string; today: string; state: MonthState; events: FinancialEvent[]; onClose: () => void;
}) {
    const [year, mon] = month.split('-').map(Number);
    const monthName = new Date(year, mon - 1, 1).toLocaleDateString('ru-RU', { month: 'long' });
    const head = sheetHead(r, state, monthName);
    const weeks = r.type === 'EXPENSE' ? categoryWeeks(events, r.name, year, mon - 1, today) : [];
    const kind = sheetKind(r.priority, weeks.length);
    const mine = events.filter(e => e.categoryName === r.name && e.type === r.type);
    const categoryId = mine[0]?.categoryId;
    return (
        <CategorySheet title={r.name} sub={head.sub} total={r.fact} plan={head.plan}
            chart={<DayChart series={dayPoints(events, month, r.type as 'EXPENSE' | 'INCOME', r.name)} mon={fmtDayShort(`${month}-01`).split(' ')[1]}
                today={state === 'now' ? Number(today.slice(8, 10)) : null} forecast={r.forecast} />}
            pairs={kind === 'pairs' ? namePairs(events, r.name, r.type, today) : undefined}
            weeks={kind === 'weeks' ? weeks : undefined}
            names={kind === 'weeks'
                ? recordNames(mine.filter(e => e.eventKind === 'FACT' && !(e.onCredit && e.factAmount != null)).map(e => e.description ?? ''))
                : undefined}
            journal={categoryId ? journalLink(categoryId, month) : undefined}
            onClose={onClose} />
    );
}

export default function Analytics({ refreshSignal }: { refreshSignal?: number }) {
    const [params, setParams] = useSearchParams();
    const today = todayIso(new Date());
    const current = today.slice(0, 7);
    const month = monthParam(params.get('month')) ?? current;
    const [year, mon] = month.split('-').map(Number);

    // Отчёт и записи — вместе с месяцем, к которому прочитаны: после смены месяца прежние суммы под новым заголовком не
    // стоят (ревью Gemini на #257), а перечитывание того же месяца после записи меняет числа на месте, без мигания.
    const [loaded, setLoaded] = useState<Loaded | null>(null);
    const [failed, setFailed] = useState<string | null>(null);
    const [again, setAgain] = useState(0);
    useEffect(() => {
        let live = true;
        const last = new Date(year, mon, 0).getDate();
        const before = addMonth(month, -1);
        const beforeLast = new Date(+before.slice(0, 4), +before.slice(5, 7), 0).getDate();
        // П8 — дополнения экрана: ошибка любого — его на экране нет, экран не ломается. Ждём их вместе с отчётом, чтобы
        // плашки не вставали позже и не сдвигали прочитанное; у последнего прошедшего месяца — ещё год строк вперёд.
        Promise.all([
            fetchAnalyticsReport(`${month}-01`),
            fetchEvents(`${month}-01`, `${month}-${last}`),
            // «К концу ~» — только у идущего месяца: прогноз дашборда считает текущий (задача 3.1).
            month === current ? fetchDashboard().then(d => d.progressBars, () => [] as CategoryProgressBar[]) : Promise.resolve([]),
            month < current ? fetchMultiMonthReport(`${addMonth(month, -3)}-01`, `${before}-${beforeLast}`).catch(() => null) : Promise.resolve(null),
            month <= current
                ? Promise.all([fetchAccounts(), fetchCheckpoints(), fetchFunds()])
                    .then(([accounts, checkpoints, f]) => ({ accounts, checkpoints, funds: f.funds }), () => null)
                : Promise.resolve(null),
        ]).then(async ([report, events, bars, multi, cards]) => {
            const plan = month === addMonth(current, -1) && multi
                ? await loadPlanHints(today, { report, events, multi }).catch(() => null) : null;
            if (live) { setLoaded({ month, report, events, bars, multi, plan, cards }); setFailed(null); }
        }, () => { if (live) setFailed(month); });
        return () => { live = false; };
    }, [month, year, mon, current, today, refreshSignal, again]);

    useEffect(() => {
        const reload = () => setAgain(n => n + 1);
        window.addEventListener(CHANGED, reload);
        return () => window.removeEventListener(CHANGED, reload);
    }, []);

    // Подсказки первого раза (п. 9) — ключ и выключатель те же, что у «Сегодня» и «Журнала».
    const [hints, setHints] = useState<HintsSettings | null>(null);
    useEffect(() => { loadHints().then(setHints).catch(() => setHints(null)); }, []);
    const changeHints = (next: HintsSettings) => { setHints(next); saveHints(next); };

    const go = (next: string) => setParams(next === current ? {} : { month: next }, { replace: true });
    const data = loaded?.month === month ? loaded : null;

    return (
        <div className="px-4 pb-8 pt-3 font-sf text-sf-ink lg:pt-4">
            <MonthPicker year={year} month={mon - 1} onChange={(y, m) => go(ym(y, m))} loadMonths={fetchEventMonths} />
            {!data && failed === month && (
                <div role="alert" className="flex flex-col items-center gap-3 py-10 text-center text-sf-body text-sf-muted">
                    Не удалось загрузить
                    <Button size="s" onClick={() => { setFailed(null); setAgain(n => n + 1); }}>Повторить</Button>
                </div>
            )}
            {!data && failed !== month && <p className="animate-pulse py-10 text-center text-sf-note text-sf-muted">Загрузка...</p>}
            {data && (
                <TotalsBody key={month} month={month} today={today} data={data} hints={hints} onHints={changeHints} onGo={go}
                    category={params.get('category')}
                    onCategoryClosed={() => setParams(p => { const n = new URLSearchParams(p); n.delete('category'); return n; }, { replace: true })} />
            )}
        </div>
    );
}
