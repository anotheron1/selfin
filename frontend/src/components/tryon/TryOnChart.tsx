import { buildLinePoints, computeDomain, makeScales } from '../../lib/trajectoryChart';
import { fmtDayShort } from '../../lib/format';

const W = 600;
const H = 200;
const PAD_X = 6;
const TOP = 18;
const FLOOR = 176;

/**
 * Остаток по дням на «Примерить покупку» и в «Решить» (срез 6, пп. 10, 13; S6-PA, S6-PD2): «как сейчас» — пунктиром,
 * «со всем примеренным» — линией, до конца срока. Ниже нуля — песком, без красного (правило 12). Нажатие на день —
 * лист дня (ANO-112); метки — где примеренное уходит.
 */
export default function TryOnChart({ dates, base, fit, marks = [], onDay, label }: {
    dates: string[];
    /** «Как сейчас»; null — одна линия. */
    base: number[] | null;
    fit: number[];
    marks?: { date: string; name: string }[];
    onDay?: (date: string) => void;
    label: string;
}) {
    const n = dates.length;
    if (n === 0) return null;
    const domain = computeDomain([...fit, ...(base ?? [])]);
    const { x, y } = makeScales(n, domain, W, PAD_X, TOP, FLOOR);
    const y0 = y(0);
    const pick = (e: React.MouseEvent<SVGSVGElement>) => {
        if (!onDay) return;
        const r = e.currentTarget.getBoundingClientRect();
        const i = Math.round(((e.clientX - r.left) / r.width * W - PAD_X) / (W - 2 * PAD_X) * (n - 1));
        onDay(dates[Math.min(n - 1, Math.max(0, i))]);
    };
    return (
        <div className="flex flex-col gap-1">
            <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={label} onClick={pick}
                className={onDay ? 'block w-full cursor-pointer' : 'block w-full'}>
                {domain.min < 0 && <rect x={PAD_X} y={y0} width={W - 2 * PAD_X} height={y(domain.min) - y0} fill="var(--sf-kind-ozh-bg)" />}
                <line x1={PAD_X} x2={W - PAD_X} y1={y0} y2={y0} stroke="var(--sf-kind-ozh)" strokeDasharray="3 4" strokeWidth={1} />
                {domain.min < 0 && <text x={W - PAD_X} y={y0 - 4} textAnchor="end" fontSize={11} fill="var(--sf-kind-ozh)">0 ₽</text>}
                {marks.map(m => {
                    const i = dates.indexOf(m.date);
                    if (i < 0) return null;
                    return (
                        <g key={`${m.name}${m.date}`}>
                            <line x1={x(i)} x2={x(i)} y1={TOP - 6} y2={FLOOR} stroke="var(--sf-kind-hot)" strokeDasharray="2 3" strokeWidth={1} />
                            <text x={Math.min(x(i) + 4, W - 120)} y={TOP} fontSize={11} fill="var(--sf-kind-hot)">{m.name} {fmtDayShort(m.date)}</text>
                        </g>
                    );
                })}
                {base && <polyline points={buildLinePoints(base, W, PAD_X, TOP, FLOOR, domain)} fill="none" stroke="var(--sf-muted)"
                    strokeOpacity={0.6} strokeWidth={1.5} strokeDasharray="4 4" strokeLinejoin="round" />}
                <polyline points={buildLinePoints(fit, W, PAD_X, TOP, FLOOR, domain)} fill="none" stroke="var(--sf-accent)"
                    strokeWidth={2.5} strokeLinejoin="round" />
            </svg>
            <div className="flex justify-between px-1 text-sf-caption text-sf-muted">
                <span>{fmtDayShort(dates[0])}</span><span>{fmtDayShort(dates[n - 1])}</span>
            </div>
        </div>
    );
}
