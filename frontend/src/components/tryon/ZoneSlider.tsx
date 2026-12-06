/**
 * Ползунок «Решить» (срез 6, п. 13; S6-PD2): одна дорожка, на ней зона «влезает» — зелёным, остальное — песком; ручка —
 * кольцо. Под ним настоящий `input type="range"`: клавиши, диктор и касание — его.
 *
 * @param fit где влезает — [от, до] в единицах ползунка; null — зон нет (ещё не посчитано)
 */
export default function ZoneSlider({ label, min, max, step = 1, value, empty = false, fit, valueText, onChange }: {
    label: string;
    min: number;
    max: number;
    step?: number;
    value: number;
    /** Значения ещё нет («Когда» у хотелки без срока): ручки нет, пока не тронули. */
    empty?: boolean;
    fit: [number, number] | null;
    valueText: string;
    onChange: (v: number) => void;
}) {
    const span = max - min || 1;
    const pct = (v: number) => Math.min(100, Math.max(0, ((v - min) / span) * 100));
    const green = 'var(--sf-land-mid)';
    const sand = 'var(--sf-kind-ozh-bg)';
    const track = fit == null
        ? 'var(--sf-chip)'
        : `linear-gradient(90deg, ${sand} 0 ${pct(fit[0])}%, ${green} ${pct(fit[0])}% ${pct(fit[1])}%, ${sand} ${pct(fit[1])}% 100%)`;
    const zone = fit == null || empty ? undefined : value >= fit[0] && value <= fit[1] ? 'fit' : 'sand';
    return (
        <div className="relative h-8" data-zone={zone}>
            <span aria-hidden="true" className="absolute inset-x-[13px] top-1/2 h-2.5 -translate-y-1/2 rounded-sf-pill" style={{ background: track }} />
            {!empty && <span aria-hidden="true" className="absolute top-1/2 size-[26px] -translate-x-1/2 -translate-y-1/2 rounded-full border-[3px] border-sf-accent bg-sf-page"
                style={{ left: `calc(13px + (100% - 26px) * ${pct(value) / 100})` }} />}
            <input type="range" min={min} max={max} step={step} value={Math.min(max, Math.max(min, value))}
                aria-label={label} aria-valuetext={valueText}
                onChange={e => onChange(Number(e.target.value))}
                className="absolute inset-0 h-full w-full cursor-pointer opacity-0" />
        </div>
    );
}
