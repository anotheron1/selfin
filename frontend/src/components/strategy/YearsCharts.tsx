import type { StrategyTimelinePointDto } from '../../types/api';
import { cn } from '@/lib/utils';
import { fmtNum } from '../../lib/format';
import { belowReserve, belowThreshold, monthWord } from '../../lib/years';

/**
 * Два графика «На годы вперёд» (срез 6, п. 20; S6-YA, S6-X3): капитал линией и «на картах на конец месяца» столбиками.
 * Нажатие на месяц любого графика открывает один лист месяца (Г8). Линия — SVG, растянутый по рамке
 * (`preserveAspectRatio="none"`, толщина — `non-scaling-stroke`), точки, подписи и места нажатия — HTML поверх:
 * их не растягивает, и на 390 и на 1440 график один.
 */

type Point = StrategyTimelinePointDto;

/** Подпись месяца под столбиком: «дек»; на трёх годах — только январь годом, 36 подписей не помещаются. */
const shortMonth = (ym: string, many: boolean) => {
    const [y, m] = ym.split('-').map(Number);
    if (many) return m === 1 ? String(y) : '';
    return new Date(y, m - 1, 1).toLocaleDateString('ru-RU', { month: 'short' }).replace('.', '');
};

/** Шкала значений в проценты высоты: снизу вверх, с полями, плоская линия — посередине. */
function scale(values: number[]) {
    let lo = Math.min(...values), hi = Math.max(...values);
    if (lo === hi) { lo -= 1; hi += 1; }
    const pad = (hi - lo) * 0.08;
    lo -= pad; hi += pad;
    return (v: number) => ((v - lo) / (hi - lo)) * 100;
}

export function CapitalChart({ now, months, current, fan, tried, triedName, threshold, onMonth }: {
    now: Point;
    months: Point[];
    current: string;
    /** Разброс серым — когда истории хватает (Г3). */
    fan: boolean;
    /** Капитал с примеренным по будущим месяцам; null — пунктира нет. */
    tried: number[] | null;
    triedName: string | null;
    threshold: number | null;
    onMonth: (p: Point) => void;
}) {
    const all = [now, ...months];
    // Разброс капитала — разброс остатка: прогноз обычных трат двигает только деньги на картах.
    // У текущего месяца разброс нулевой — полоса начинается точкой.
    const spread = (p: Point) => (fan && p.balanceLow != null && p.balanceHigh != null
        ? [p.capital - (p.balance - p.balanceLow), p.capital + (p.balanceHigh - p.balance)] as const : null);
    const bands = all.map(spread);
    const y = scale([
        ...all.map(p => p.capital),
        ...bands.flatMap(b => (b ? [...b] : [])),
        ...(tried ?? []),
        ...(threshold != null ? [threshold] : []),
    ]);
    const x = (i: number) => (i / Math.max(1, all.length - 1)) * 100;
    const line = (vals: number[]) => vals.map((v, i) => `${x(i)},${100 - y(v)}`).join(' ');
    const shownBand = bands.every(Boolean)
        ? `${bands.map((b, i) => `${x(i)},${100 - y(b![1])}`).join(' ')} ${bands.map((b, i) => `${x(i)},${100 - y(b![0])}`).reverse().join(' ')}`
        : null;
    const capital = all.map(p => p.capital);
    const end = all[all.length - 1];
    const said = `Капитал по месяцам: с ${fmtNum(Math.round(now.capital))} до ${fmtNum(Math.round(end.capital))}`
        + (triedName && tried ? `; ${triedName} — до ${fmtNum(Math.round(tried[tried.length - 1]))}` : '');
    return (
        <div className="flex flex-col gap-1">
            {/* Имя графика — у SVG: внутри role="img" кнопки месяцев диктор бы не увидел. */}
            <div className="relative h-[130px] lg:h-[220px]">
                <svg viewBox="0 0 100 100" preserveAspectRatio="none" className="absolute inset-0 size-full overflow-visible" role="img" aria-label={said}>
                    {shownBand && <polygon data-fan points={shownBand} fill="var(--sf-muted)" opacity={0.16} />}
                    <polygon points={`0,100 ${line(capital)} 100,100`} fill="color-mix(in srgb, var(--sf-accent) 16%, var(--sf-page))" />
                    {threshold != null && (
                        <line data-threshold x1={0} x2={100} y1={100 - y(threshold)} y2={100 - y(threshold)}
                            stroke="var(--sf-kind-ozh)" strokeDasharray="3 3" vectorEffect="non-scaling-stroke" />
                    )}
                    <polyline points={line(capital)} fill="none" stroke="var(--sf-accent)" strokeWidth={2} vectorEffect="non-scaling-stroke" />
                    {tried && (
                        <polyline data-tried points={line([now.capital, ...tried])} fill="none" stroke="var(--sf-kind-hot)" strokeWidth={1.5}
                            strokeDasharray="4 4" vectorEffect="non-scaling-stroke" />
                    )}
                </svg>
                {/* «Капитал не ниже» (п. 22): месяц ниже порога — точкой песком на линии. */}
                {all.map((p, i) => belowThreshold(p.capital, threshold) && (
                    <span key={p.yearMonth} data-below aria-hidden="true"
                        className="absolute size-2 -translate-x-1/2 translate-y-1/2 rounded-full bg-sf-kind-ozh"
                        style={{ left: `${x(i)}%`, bottom: `${y(p.capital)}%` }} />
                ))}
                {all.map((p, i) => (
                    <button key={p.yearMonth} type="button" onClick={() => onMonth(p)}
                        aria-label={`${i === 0 ? 'Этот месяц' : monthWord(p.yearMonth, current)}: капитал ${fmtNum(Math.round(p.capital))}`
                            + (belowThreshold(p.capital, threshold) ? ', ниже порога' : '')}
                        className="absolute inset-y-0 -translate-x-1/2 outline-none focus-visible:bg-sf-accent-soft"
                        style={{ left: `${x(i)}%`, width: `${100 / all.length}%` }} />
                ))}
            </div>
            <div className="flex justify-between text-sf-caption text-sf-muted">
                <span>сейчас</span>
                <span>{shortMonth(end.yearMonth, false)} {end.yearMonth.slice(0, 4)}</span>
            </div>
        </div>
    );
}

export function CardsChart({ months, current, nz, onMonth }: {
    months: Point[];
    current: string;
    /** НЗ на основной; 0 — не задан или на своём счёте: линии нет. */
    nz: number;
    onMonth: (p: Point) => void;
}) {
    const many = months.length > 12;
    const y = scale([0, ...months.map(p => p.balance), ...(nz > 0 ? [nz] : [])]);
    const zero = y(0);
    return (
        <div className="relative flex h-[120px] lg:h-[160px]">
            {/* Ноль — когда есть месяцы ниже него: столбик вниз от черты, а не перевёрнутый. */}
            {months.some(p => p.balance < 0) && (
                <span aria-hidden="true" className="pointer-events-none absolute inset-x-0 bottom-4 top-0">
                    <span data-zero className="absolute inset-x-0 border-t border-sf-muted" style={{ bottom: `${zero}%` }} />
                </span>
            )}
            {/* Линия НЗ — в том же поле, что столбики: над строкой подписей (h-4). */}
            {nz > 0 && (
                <span aria-hidden="true" className="pointer-events-none absolute inset-x-0 bottom-4 top-0">
                    <span data-nz className="absolute inset-x-0 border-t border-dashed border-sf-kind-ozh" style={{ bottom: `${y(nz)}%` }}>
                        <span className="absolute -top-4 right-0 text-sf-caption text-sf-kind-ozh">НЗ {fmtNum(nz)}</span>
                    </span>
                </span>
            )}
            {months.map(p => {
                const v = y(p.balance);
                const low = belowReserve(p.balance, nz);
                const label = shortMonth(p.yearMonth, many);
                return (
                    <button key={p.yearMonth} type="button" onClick={() => onMonth(p)}
                        aria-label={`${monthWord(p.yearMonth, current)}: на картах ${fmtNum(Math.round(p.balance))}`
                            + (low ? (p.balance < 0 ? ', ниже нуля' : ', ниже НЗ') : '')}
                        className="flex min-w-0 flex-1 flex-col outline-none focus-visible:bg-sf-accent-soft">
                        <span className="relative w-full flex-1">
                            <span data-bar data-low={low || undefined}
                                className={cn('absolute left-1/2 w-[64%] max-w-6 -translate-x-1/2 rounded-[4px] lg:max-w-10',
                                    low ? 'bg-sf-kind-ozh' : 'bg-[var(--sf-land-mid)]')}
                                style={{ bottom: `${Math.min(v, zero)}%`, height: `${Math.max(Math.abs(v - zero), 1)}%` }} />
                        </span>
                        <span className="h-4 whitespace-nowrap pt-0.5 text-center text-[9px] leading-none text-sf-muted lg:text-sf-caption">{label}</span>
                    </button>
                );
            })}
        </div>
    );
}
