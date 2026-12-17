import { useEffect, useRef, useState, type KeyboardEvent, type MouseEvent } from 'react';
import type { Account, CapitalItem } from '../../types/api';
import {
    buildMoneyLandscape, LINE_STEP, lineW, type MoneyData, type MoneyGroup, type MoneyLabel, type MoneyScape, type MoneySize,
} from '../../lib/moneyLandscape';

/**
 * Горы «Денег» — шапка над списком (решение 64; доски T4-1d, T5-E*, T5-Wd). Рисует только то, что посчитал
 * `buildMoneyLandscape`. Посёлок и хребет долгов по нажатию раскрываются строками «из чего»; нажатая строка открывает
 * лист вещи или карты; нажатие мимо — снова одна сумма (решение 62, доска S4-R10).
 */

/** Цвета «Денег» сверх слоёв гор: луг и ёлки посёлка — зеленью склона «Сегодня», вещи — силуэтом, тёплое — только окно. */
const C = {
    debt: 'var(--sf-land-debt)', meadow: 'var(--sf-slope)', fir: 'var(--sf-usual)', near: 'var(--sf-land-near)',
    thing: 'var(--sf-land-thing)', road: 'var(--sf-land-road)', window: 'var(--sf-land-window)',
    // До вливания П5 — его имена переменных (LAND_COLORS.sun, .glow); после — импорт оттуда.
    sun: 'var(--sf-sun-disc)', glow: 'var(--sf-sun-glow)',
    text: 'var(--sf-ink)', halo: 'var(--sf-sky-bottom)',
};

export type Open = 'village' | 'debts' | null;

export interface MoneyLandscapeProps {
    data: MoneyData;
    size: MoneySize;
    onAccount: (a: Account) => void;
    onItem: (i: CapitalItem) => void;
}

export function MoneyLandscape(p: MoneyLandscapeProps) {
    const [open, setOpen] = useState<Open>(null);
    const box = useRef<HTMLDivElement>(null);
    // Раскрытое сворачивается нажатием в любом месте экрана мимо гор и клавишей Escape (ревью П6), а не только по рисунку.
    useEffect(() => {
        if (!open) return;
        const away = (e: PointerEvent) => { if (!box.current?.contains(e.target as Node)) setOpen(null); };
        const esc = (e: globalThis.KeyboardEvent) => { if (e.key === 'Escape') setOpen(null); };
        document.addEventListener('pointerdown', away);
        document.addEventListener('keydown', esc);
        return () => { document.removeEventListener('pointerdown', away); document.removeEventListener('keydown', esc); };
    }, [open]);
    // Лист вещи или карты открылся — горы под ним уже свёрнуты.
    const shut = <T,>(f: (x: T) => void) => (x: T) => { setOpen(null); f(x); };
    return (
        <div ref={box}>
            <MoneyScene m={buildMoneyLandscape(p.data, p.size)} id={`sf-money-${p.size}`} open={open} onOpen={setOpen}
                onAccount={shut(p.onAccount)} onItem={shut(p.onItem)} />
        </div>
    );
}

/** Вид без своего состояния — его проверяет разметка (money.test.tsx); раскрытие держит `MoneyLandscape`. */
export function MoneyScene({ m, id, open, onOpen, onAccount, onItem }: {
    m: MoneyScape; id: string; open: Open; onOpen: (o: Open) => void;
    onAccount: (a: Account) => void; onItem: (i: CapitalItem) => void;
}) {
    return (
        <svg viewBox={`0 0 ${m.w} ${m.h}`} role="group" aria-label={m.aria} className="block h-auto w-full select-none"
            onClick={() => onOpen(null)}>
            <defs>
                <radialGradient id={`${id}-glow`}>
                    <stop offset="0" stopColor={C.glow} stopOpacity=".95" />
                    <stop offset=".35" stopColor={C.glow} stopOpacity=".45" />
                    <stop offset="1" stopColor={C.glow} stopOpacity="0" />
                </radialGradient>
                {m.layers.map((l, i) => (
                    <linearGradient key={i} id={`${id}-air-${i}`} gradientUnits="userSpaceOnUse" x1="0" y1={l.haze.y0} x2="0" y2={l.haze.y1}>
                        <stop offset="0" stopColor={l.haze.air} stopOpacity="0" />
                        <stop offset="1" stopColor={l.haze.air} stopOpacity={l.haze.opacity} />
                    </linearGradient>
                ))}
            </defs>
            <g aria-hidden="true">
                {m.debtRidge && <polygon data-layer="debts" points={m.debtRidge} fill={C.debt} />}
                {/* Солнце — свет, а не мишень (П9): диск со свечением, за дальними вершинами. */}
                <circle cx={m.sun.x} cy={m.sun.y} r={m.sun.r * 6} fill={`url(#${id}-glow)`} />
                <circle cx={m.sun.x} cy={m.sun.y} r={m.sun.r} fill={C.sun} />
                {/* П5: слои — LandArtLayers из components/today/Landscape.tsx после вливания П5. */}
                {m.layers.map((l, i) => (
                    <g key={i} data-layer={['far', 'mid', 'near'][i]}>
                        <polygon points={l.points} fill={l.fill} />
                        <polygon points={l.points} fill={`url(#${id}-air-${i})`} />
                    </g>
                ))}
                <path d={m.hillFirs} fill={C.near} />
                <polygon data-layer="meadow" points={m.meadow} fill={C.meadow} />
                {m.road && <path data-layer="road" d={m.road} fill={C.road} />}
                <path d={m.villageFirs} fill={C.fir} />
                {m.things.map((t, i) => (
                    <g key={i} data-thing={t.kind}>
                        <path d={t.d} fill={C.thing} />
                        {t.window && <rect x={t.window.x} y={t.window.y} width={t.window.w} height={t.window.h} fill={C.window} />}
                    </g>
                ))}
                <g opacity={open ? DIM : 1}>{m.peaks.map(l => <Label key={`${l.name}${l.x}`} l={l} />)}</g>
            </g>
            {m.village && <Group g={m.village} name="village" open={open} onOpen={onOpen} onAccount={onAccount} onItem={onItem} />}
            {m.debts && <Group g={m.debts} name="debts" open={open} onOpen={onOpen} onAccount={onAccount} onItem={onItem} />}
        </svg>
    );
}

/** Пока посёлок или долги раскрыты, остальные подписи гаснут: строки «из чего» шире одной суммы и легли бы на них. */
const DIM = 0.2;

/** Подписи — пунктиром к полупрозрачной сумме, мелко и в тон, без флажков и обводок (решение 61, П10). */
const TEXT = { fill: C.text, stroke: C.halo, strokeWidth: 3, strokeLinejoin: 'round', paintOrder: 'stroke' } as const;

function Lead({ l }: { l: MoneyLabel }) {
    const [x1, y1, x2, y2] = l.lead;
    return <path d={`M${x1},${y1} L${x2},${y2}`} stroke={C.text} strokeOpacity=".42" strokeWidth="1.2" strokeDasharray="2 3" strokeLinecap="round" />;
}

function Label({ l }: { l: MoneyLabel }) {
    return (
        <g>
            <Lead l={l} />
            <text x={l.x} y={l.y} textAnchor={l.anchor} fontSize="11" fontWeight="500" fillOpacity=".72" {...TEXT}>{l.name}</text>
            <text x={l.x} y={l.y + 14} textAnchor={l.anchor} fontSize="12.5" fontWeight="600" fillOpacity=".78" {...TEXT}>{l.sum}</text>
        </g>
    );
}

const onKeys = (act: () => void) => (e: KeyboardEvent) => {
    if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); e.stopPropagation(); act(); }
};

/** Посёлок или хребет долгов: одна сумма; нажатие — строки «имя сумма» на её месте, снизу вверх. */
export function Group({ g, name, open, onOpen, onAccount, onItem }: {
    g: MoneyGroup; name: 'village' | 'debts'; open: Open; onOpen: (o: Open) => void;
    onAccount: (a: Account) => void; onItem: (i: CapitalItem) => void;
}) {
    const expanded = open === name;
    const toggle = () => onOpen(expanded ? null : name);
    // Не из чего раскрывать (долг без строк) — просто подпись.
    if (!g.lines.length) return <g data-group={name} opacity={open ? DIM : 1}><Label l={g} /></g>;
    return (
        <g data-group={name}>
            <g role="button" tabIndex={0} aria-expanded={expanded} className="cursor-pointer"
                aria-label={`${g.name} ${g.sum} — из чего`}
                onClick={e => { e.stopPropagation(); toggle(); }} onKeyDown={onKeys(toggle)}>
                <rect x={g.hit.x} y={g.hit.y} width={g.hit.w} height={g.hit.h} fill="transparent" />
                {!expanded && <g opacity={open ? DIM : 1}><Label l={g} /></g>}
            </g>
            {expanded && <>
                <Lead l={g} />
                {g.lines.map((ln, i) => {
                    const show = () => { if (ln.account) onAccount(ln.account); else if (ln.item) onItem(ln.item); };
                    const y = g.lineY[i];
                    const w = lineW(ln) + 12;
                    const text = (
                        <text x={g.x} y={y} textAnchor={g.anchor} fontSize="12" {...TEXT}>
                            <tspan fontWeight="500" fillOpacity=".72">{ln.name} </tspan>
                            <tspan fontWeight="600" fillOpacity=".78">{ln.sum}</tspan>
                        </text>
                    );
                    if (!ln.account && !ln.item) return <g key={i}>{text}</g>;   // «ещё N» — не открывается
                    // Нажимается вся строка, а не буквы: строки идут вплотную, шаг — LINE_STEP.
                    return (
                        <g key={i} role="button" tabIndex={0} className="cursor-pointer" aria-label={`${ln.name} ${ln.sum} — открыть`}
                            onClick={(e: MouseEvent) => { e.stopPropagation(); show(); }} onKeyDown={onKeys(show)}>
                            <rect x={g.anchor === 'middle' ? g.x - w / 2 : g.x - 6} y={y - LINE_STEP + 3.5} width={w} height={LINE_STEP}
                                fill="transparent" />
                            {text}
                        </g>
                    );
                })}
            </>}
        </g>
    );
}
