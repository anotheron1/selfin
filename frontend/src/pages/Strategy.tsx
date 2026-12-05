import { useCallback, useEffect, useRef, useState } from 'react';
import { Button, Chip, Choices } from '@/ds';
import { cn } from '@/lib/utils';
import {
    fetchMe, fetchPocket, fetchStrategyTimeline, fetchWishlistSimulation, recomputeWishlistItem, updateWishlistSettings,
} from '../api';
import { CapitalChart, CardsChart } from '../components/strategy/YearsCharts';
import MonthSheet from '../components/strategy/MonthSheet';
import { AmountInput, amountValue } from '../components/ui/amount-input';
import { serverTodayIso } from '../lib/factDate';
import { loadSandbox } from '../lib/sandboxStorage';
import { writeFailure } from '../lib/writeFailure';
import {
    SPANS, ahead, bigPhrase, capitalPhrase, hasForecast, lowestPhrase, monthSheet, planOnly, triedCapital, triedEntries,
    triedLabel, type Phrase, type Span,
} from '../lib/years';
import type { MonthDelta, StrategyTimelineDto } from '../types/api';

/**
 * «На годы вперёд» (срез 6, пп. 19–23; доски S6-YA, S6-YM, S6-YE, на 1440 — S6-X3): фразами и двумя графиками.
 * Капитал линией, разброс серым; «на картах на конец месяца» столбиками с линией НЗ; примеренное на «Примерить
 * покупку» — пунктиром; нажатие на месяц — лист месяца. «Капитал не ниже» хранится на бэке; «Год · 3 года» и «Только
 * план» между входами не запоминаются. Опись Г1–Г9, П15, П16 — в спеке.
 */

export interface Tried { names: string[]; deltas: MonthDelta[][] }

function Phrases({ list }: { list: Phrase[] }) {
    return (
        <div className="flex flex-col px-1">
            {list.map(f => (
                <div key={f.lead} className="flex flex-col gap-0.5 border-b border-sf-rule py-2.5">
                    <span className={cn('text-sf-body leading-[1.4]', f.sand && 'text-sf-kind-ozh')}>{f.lead}</span>
                    {f.rest && <span className="text-sf-label leading-[1.4] text-sf-muted">{f.rest}</span>}
                </div>
            ))}
        </div>
    );
}

/** «Капитал не ниже» (п. 22, П15): порог хранится на бэке, как «Мин. капитал» раньше; запись — через 800 мс тишины. */
function ThresholdRow({ initial, onChange }: { initial: number | null; onChange: (v: number | null) => void }) {
    const [raw, setRaw] = useState(initial != null ? String(initial) : '');
    const [error, setError] = useState<string | null>(null);
    const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
    /** Отложенная запись: ушёл с экрана раньше 800 мс — порог всё равно записывается. */
    const pending = useRef<(() => void) | null>(null);
    useEffect(() => () => {
        if (timer.current) clearTimeout(timer.current);
        pending.current?.();
    }, []);
    const change = (next: string) => {
        setRaw(next);
        const empty = next.trim() === '';
        const value = empty ? null : amountValue(next);   // ANO-33: и «1 450 000», и выражение
        if (!empty && value == null) return;   // «1 450+» — недописанное: прежний порог не стирается
        onChange(value);
        if (timer.current) clearTimeout(timer.current);
        pending.current = () => {
            pending.current = null;
            setError(null);
            updateWishlistSettings({ capitalThresholdRub: value }).catch(e => setError(writeFailure(e)));
        };
        timer.current = setTimeout(() => pending.current?.(), 800);
    };
    return (
        <div className="flex flex-col gap-1 border-t border-sf-rule px-1 py-3">
            <div className="flex items-center gap-2.5">
                <span className="flex flex-1 flex-col">
                    <span className="text-sf-control">Капитал не ниже</span>
                    <span className="text-sf-label leading-[1.4] text-sf-muted">отмечу месяцы, где ниже — песком</span>
                </span>
                <AmountInput value={raw} onChange={change} placeholder="не задано" aria-label="Капитал не ниже, ₽" hidePreview
                    className="h-9 w-36 rounded-sf-field border-0 bg-sf-plate text-right text-sf-control" />
            </div>
            {error && <span className="text-sf-label text-sf-error">{error}</span>}
        </div>
    );
}

/** Экран по прочитанным числам — без сети: разметку проверяют тесты, нажатия — стенд. */
export function YearsView({ timeline, nz, threshold, tried, initialSpan = 'year', initialOnly = false, controls }: {
    timeline: StrategyTimelineDto;
    /** НЗ, который держит «Свободно»: на основной — его сумма, на своём счёте — 0. */
    nz: number;
    threshold: number | null;
    tried: Tried | null;
    initialSpan?: Span;
    initialOnly?: boolean;
    /** «Капитал не ниже» — поле со своей записью; в тестах — без него. */
    controls?: React.ReactNode;
}) {
    const [span, setSpan] = useState<Span>(initialSpan);
    const [only, setOnly] = useState(initialOnly);
    const [open, setOpen] = useState<string | null>(null);
    const forecast = hasForecast(timeline.points);
    const points = only && forecast ? timeline.points.map(planOnly) : timeline.points;
    const view = ahead(points, span);
    if (!view) return null;
    const { now, months } = view;
    const current = timeline.currentMonth;
    const fan = timeline.fanEnabled && !(only && forecast);
    const triedLine = tried ? triedCapital(months, tried.deltas) : null;
    const triedName = tried && tried.names.length > 0 ? triedLabel(tried.names) : null;
    const phrases = [
        // «Только план»: прогноза обычных трат на экране нет — и фраза о капитале без него.
        capitalPhrase(now, months, span, forecast && !only),
        ...(forecast ? [] : [{ lead: 'Пока считаю только по плану.',
            rest: 'Обычные траты войдут в прогноз, когда наберётся 3 месяца записей. Без них число выше, чем будет на деле.' }]),
        lowestPhrase(months, nz, current),
        bigPhrase(months, current),
    ].filter((f): f is Phrase => f != null);
    const openPoint = open ? points.find(p => p.yearMonth === open) : null;
    const pick = (p: { yearMonth: string }) => setOpen(p.yearMonth);

    return (
        <div className="flex flex-col gap-3 lg:grid lg:grid-cols-[minmax(0,1fr)_440px] lg:items-start lg:gap-x-10 lg:gap-y-4">
            <Choices name="years-span" label="На сколько вперёд" look="chip" options={SPANS} value={span}
                onChange={v => setSpan(v as Span)} className="order-1 pt-3 lg:col-start-1 lg:row-start-1" />
            {/* Фразы и настройки — одна колонка на 1440 (S6-X3); на 390 настройки уходят под графики (S6-YA). */}
            <div className="contents lg:col-start-2 lg:row-span-3 lg:row-start-1 lg:flex lg:flex-col lg:pt-11">
                <div className="order-2"><Phrases list={phrases} /></div>
                <div className="order-5 flex flex-col">
                    {controls}
                    {forecast && (
                        <div className="px-1 pt-1">
                            <Chip aria-pressed={only} onClick={() => setOnly(v => !v)}
                                className={cn(only && 'bg-sf-accent font-medium text-sf-on-accent hover:bg-sf-accent-hover active:bg-sf-accent-press')}>
                                Только план, без обычных трат
                            </Chip>
                        </div>
                    )}
                </div>
            </div>
            <section className="order-3 flex flex-col gap-2 rounded-sf-plate bg-sf-plate px-3 py-3.5 lg:col-start-1 lg:row-start-2 lg:px-5 lg:py-[18px]">
                <div className="flex items-baseline justify-between gap-2.5">
                    <h2 className="text-sf-control font-semibold lg:text-sf-body">Капитал</h2>
                    {triedLine && triedName && (
                        <span className="flex min-w-0 items-center gap-1.5 text-sf-label text-sf-kind-hot">
                            <span aria-hidden="true" className="w-4 shrink-0 border-t-2 border-dashed border-sf-kind-hot" />
                            <span className="truncate">{triedName}</span>
                        </span>
                    )}
                </div>
                <CapitalChart now={now} months={months} current={current} fan={fan} tried={triedLine} triedName={triedName}
                    threshold={threshold} onMonth={pick} />
                {fan && <p className="text-sf-label leading-[1.4] text-sf-muted">Серым — разброс прогноза, когда истории хватает.</p>}
            </section>
            <section className="order-4 flex flex-col gap-2 rounded-sf-plate bg-sf-plate px-3 py-3.5 lg:col-start-1 lg:row-start-3 lg:px-5 lg:py-[18px]">
                <h2 className="text-sf-control font-semibold lg:text-sf-body">На картах на конец месяца</h2>
                <CardsChart months={months} current={current} nz={nz} onMonth={pick} />
                <p className="text-sf-label leading-[1.4] text-sf-muted">
                    Нажми на месяц — пришло и ушло по категориям, что есть и что должен, «Открыть журнал».
                </p>
            </section>
            {openPoint && <MonthSheet sheet={monthSheet(openPoint, nz, current, fan)} onClose={() => setOpen(null)} />}
        </div>
    );
}

interface Loaded { timeline: StrategyTimelineDto; nz: number; threshold: number | null }

export default function Strategy() {
    const [data, setData] = useState<Loaded | null>(null);
    const [failed, setFailed] = useState(false);
    const [threshold, setThreshold] = useState<number | null>(null);
    const [tried, setTried] = useState<Tried | null>(null);
    const [tick, setTick] = useState(0);

    useEffect(() => {
        let cancelled = false;
        setFailed(false);
        Promise.all([fetchStrategyTimeline({ horizonMonths: 36, withBreakdown: true }), fetchWishlistSimulation(36), fetchPocket()])
            .then(async ([timeline, sim, pocket]) => {
                if (cancelled) return;
                // Р5: НЗ — тот, что держит «Свободно» (на основной — его сумма, на своём счёте — 0), как у «Что с капиталом».
                setData({ timeline, nz: Number(pocket.buffer), threshold: sim.thresholds.capitalThresholdRub });
                setThreshold(sim.thresholds.capitalThresholdRub);
                // Примеренное — черновик «Примерить покупку» (п. 20). Не вышло — пунктира нет, экран остаётся.
                try {
                    const me = await fetchMe().catch(() => null);
                    const entries = me ? triedEntries(loadSandbox(me.id), sim.items, serverTodayIso(new Date())) : [];
                    const done = await Promise.allSettled(entries.map(e => recomputeWishlistItem(e.body)));
                    if (cancelled) return;
                    // Пустая дельта — покупка вне шкалы: её имени в подписи пунктира не место.
                    const ok = entries.flatMap((e, i) => {
                        const d = done[i];
                        return d.status === 'fulfilled' && d.value.delta.length > 0 ? [{ name: e.name, delta: d.value.delta }] : [];
                    });
                    setTried(ok.length ? { names: ok.map(x => x.name), deltas: ok.map(x => x.delta) } : null);
                } catch {
                    if (!cancelled) setTried(null);
                }
            })
            .catch(() => { if (!cancelled) setFailed(true); });   // ANO-245: текст бэка — по-английски
        return () => { cancelled = true; };
    }, [tick]);

    const retry = useCallback(() => { setData(null); setTick(t => t + 1); }, []);

    if (failed) return (
        <div className="p-6 text-center font-sf">
            <p className="mb-3 text-sf-note">Не удалось загрузить «На годы вперёд»</p>
            <Button size="s" onClick={retry}>Повторить</Button>
        </div>
    );
    if (!data) return <div className="animate-pulse p-6 text-center font-sf text-sf-muted">Загрузка…</div>;
    return (
        <div className="px-sf-gutter pb-8 font-sf text-sf-ink">
            <YearsView timeline={data.timeline} nz={data.nz} threshold={threshold} tried={tried}
                controls={<ThresholdRow initial={data.threshold} onChange={setThreshold} />} />
        </div>
    );
}
