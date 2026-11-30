import { Link } from 'react-router-dom';
import { List } from 'lucide-react';
import { buttonVariants, Money } from '@/ds';
import { cn } from '@/lib/utils';
import FormSheet from '../FormSheet';
import { fmtNum } from '../../lib/format';
import type { DaySeries, NamePair, WeekLine } from '../../lib/monthTotals';

/**
 * «По дням» (срез 5, пп. 10, 11; доски S5-D1, S5-W2, S5-X1) — бывшая «Динамика месяца»: записанное нарастающим
 * итогом, план ступенями. В идущем месяце записанное кончается сегодня, черта — «сегодня»; пунктир к концу месяца —
 * только у категории с прогнозом.
 */
export function DayChart({ series, mon, today, forecast = null }: {
    series: DaySeries;
    /** «окт.» — подпись последнего дня. */
    mon: string;
    /** День «сегодня» идущего месяца; null — месяц кончился или впереди. */
    today: number | null;
    forecast?: number | null;
}) {
    const W = 350, H = 132, L = 4, R = 4, TOP = 10, B = 22;
    const { days } = series;
    const lastFact = series.fact.at(-1)?.[1] ?? 0;
    const lastPlan = series.plan.at(-1)?.[1] ?? 0;
    const max = Math.max(1, lastFact, lastPlan, forecast ?? 0) * 1.06;
    const x = (d: number) => L + ((d - 1) / Math.max(1, days - 1)) * (W - L - R);
    const y = (v: number) => TOP + (1 - v / max) * (H - TOP - B);
    const steps = (pts: [number, number][], end: number) => {
        let d = `M${x(1)},${y(0)}`;
        let last = 0;
        for (const [day, v] of pts) { d += ` L${x(day)},${y(last)} L${x(day)},${y(v)}`; last = v; }
        return `${d} L${x(end)},${y(last)}`;
    };
    const factEnd = today ?? days;
    const said = `записано ${fmtNum(lastFact)}, по плану ${fmtNum(lastPlan)}${forecast != null ? `, к концу месяца ~${fmtNum(forecast)}` : ''}`;
    return (
        <div className="flex flex-col gap-1">
            <svg viewBox={`0 0 ${W} ${H}`} className="block w-full" role="img" aria-label={`По дням: ${said}`}>
                <line x1={L} y1={y(0)} x2={W - R} y2={y(0)} stroke="var(--sf-rule)" />
                <path d={steps(series.plan, days)} fill="none" stroke="var(--sf-ink)" strokeWidth={1.5} strokeDasharray="4 3" />
                <path d={steps(series.fact, factEnd)} fill="none" stroke="var(--sf-accent)" strokeWidth={2.2} strokeLinejoin="round" />
                {forecast != null && today != null && (
                    <path d={`M${x(today)},${y(lastFact)} L${x(days)},${y(forecast)}`} fill="none" stroke="var(--sf-kind-ozh)" strokeWidth={1.6} strokeDasharray="3 3" />
                )}
                {today != null && (
                    <line x1={x(today)} y1={TOP - 6} x2={x(today)} y2={y(0)} stroke="var(--sf-accent)" strokeDasharray="2 2" opacity={0.6} />
                )}
                {[1, 10, 20, days].map(t => (
                    <text key={t} x={x(t)} y={H - 6} fontSize={11} fill="var(--sf-muted)" fontFamily="Geologica,system-ui"
                        textAnchor={t === 1 ? 'start' : t === days ? 'end' : 'middle'}>{t === days ? `${t} ${mon}` : t}</text>
                ))}
            </svg>
            <div className="flex flex-wrap gap-x-3.5 gap-y-1 text-sf-label text-sf-muted">
                <span className="flex items-center gap-1.5"><span aria-hidden="true" className="h-[2.5px] w-3.5 rounded-sm bg-sf-accent" />записано</span>
                <span className="flex items-center gap-1.5"><span aria-hidden="true" className="w-3.5 border-t-[1.5px] border-dashed border-sf-ink" />по плану</span>
                {forecast != null && today != null && (
                    <span className="flex items-center gap-1.5"><span aria-hidden="true" className="w-3.5 border-t-[1.5px] border-dashed border-sf-kind-ozh" />к концу месяца</span>
                )}
                {today != null && <span>черта — сегодня</span>}
            </div>
        </div>
    );
}

/** Строка листа: имя и подпись слева, сумма справа; «впереди» — приглушённо. */
function SheetRow({ name, sub, amount, ahead }: { name: string; sub: string; amount: string; ahead: boolean }) {
    return (
        <div className="flex min-h-12 items-center justify-between gap-2.5 border-b border-sf-rule px-1 py-1.5">
            <span className="flex min-w-0 flex-col">
                <span className="text-sf-body">{name}</span>
                <span className="text-sf-label text-sf-muted">{sub}</span>
            </span>
            <span className={cn('shrink-0 whitespace-nowrap text-sf-body tabular-nums', ahead && 'text-sf-muted')}>{amount}</span>
        </div>
    );
}

/**
 * Лист категории (пп. 11–14; S5-D1, S5-D2, S5-W2): сумма крупно и «по плану», по дням, ниже — план и записи рядом по
 * имени (бронь, хотелка) или недели (ожидание). «Открыть в журнале» — поиск журнала по категории за этот месяц. На 390 —
 * снизу, на 1440 — окном посередине, как карточка журнала. Без категории — «<месяц> по дням» (390, нажатие на «Ушло»).
 */
export default function CategorySheet({ title, sub, total, plan, chart, pairs, weeks, names, journal, onClose }: {
    title: string;
    sub: string;
    total: number;
    plan: string;
    chart: React.ReactNode;
    pairs?: NamePair[];
    weeks?: WeekLine[];
    /** Записи категории строкой — под неделями ожидания. */
    names?: string;
    journal?: string;
    onClose: () => void;
}) {
    return (
        <FormSheet label={title} onClose={onClose} focusSheet>
            <div className="pr-8">
                <div className="text-[20px] font-semibold leading-tight">{title}</div>
                <div className="text-sf-note text-sf-muted">{sub}</div>
            </div>
            <div className="flex items-baseline justify-between gap-3 px-1">
                <Money value={fmtNum(total)} size="m" />
                <span className="text-right text-sf-note text-sf-muted">{plan}</span>
            </div>
            <div className="px-1">{chart}</div>
            {pairs && pairs.length > 0 && (
                <div className="flex flex-col">
                    <span className="px-1 pb-0.5 text-sf-note font-semibold text-sf-muted">План и записи — рядом по имени</span>
                    {pairs.map((p, i) => <SheetRow key={i} name={p.name} sub={p.sub} amount={p.amount} ahead={p.ahead} />)}
                </div>
            )}
            {weeks && weeks.length > 0 && (
                <div className="flex flex-col">
                    <span className="px-1 pb-0.5 text-sf-note font-semibold text-sf-muted">По неделям — строка ожидания и что к ней записано</span>
                    {weeks.map(w => <SheetRow key={w.label} name={w.label} sub={w.plan} amount={w.amount} ahead={w.ahead} />)}
                </div>
            )}
            {names && <p className="px-1 text-sf-label text-sf-muted">Записи: {names}</p>}
            {journal && (
                <Link to={journal} className={cn(buttonVariants({ variant: 'soft' }), 'w-full gap-2')}>
                    <List size={18} strokeWidth={1.8} aria-hidden="true" />Открыть в журнале
                </Link>
            )}
        </FormSheet>
    );
}
