import { useCallback, useEffect, useReducer, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { CalendarRange, ChevronRight, CreditCard, LayoutGrid, Mountain, RefreshCw, ShoppingBag } from 'lucide-react';
import { Button, Choices, Money, Plate, Tile } from '@/ds';
import { cn } from '@/lib/utils';
import { createLinkedFact, deleteEvent, fetchMe, fetchPocket } from '../api';
import { ApiError, CHANGED } from '../api/client';
import { openUpdateBalances, profileLink } from '../components/frame/AppFrame';
import { Cells } from '../components/today/Cells';
import { DaySheet } from '../components/today/DaySheet';
import { MovePlate, WatchdogPlate } from '../components/today/GapPlate';
import { DayHint } from '../components/today/HintBubble';
import { Landscape, TightDot } from '../components/today/Landscape';
import { LongHorizonChart, LongHorizonMonths } from '../components/today/LongHorizon';
import { UsualSpendingForm } from '../components/today/UsualSpendingForm';
import { WhyPlate } from '../components/today/WhyPlate';
import NzSheet from '../components/pocket/NzSheet';
import { Dialog, DialogContent, DialogTitle } from '../components/ui/dialog';
import { buildCells } from '../lib/cells';
import { needsFirstEntry } from '../lib/firstEntry';
import { serverTodayIso } from '../lib/factDate';
import { fmtDayShort } from '../lib/format';
import { buildGapMode } from '../lib/gapMode';
import { firstDay, loadHints, numberHint, PLUS_HINT, saveHints, SLOPE_HINT, type HintId } from '../lib/hints';
import { buildLandscape, type LandscapeModel } from '../lib/landscape';
import { buildLongChart, termTrajectory, type LongChartModel } from '../lib/longHorizon';
import { LatestRequests } from '../lib/latestRequests';
import type { QuickClose } from '../lib/quickClose';
import { QuickCloseGuard } from '../lib/quickCloseGuard';
import { buildBreakHint } from '../lib/reanchor';
import { watchdogView } from '../lib/tightPoint';
import { buildWatchdogAlert, withoutSameGap } from '../lib/watchdogAlert';
import { buildHorizonSummary } from '../lib/todayForecast';
import { createTodayPeriodLoader, type TodayPeriodState } from '../lib/todayPeriodLoader';
import { buildTodayTiles, cardsTileLabel } from '../lib/todayTiles';
import type { HintsSettings, PocketResponse, UpcomingItem } from '../types/api';

/** Периоды — прежние (опись № 18); вид календаря следует за периодом, значки меняют его вручную. */
const PERIODS = [
    { value: 'NEXT', label: 'До дохода', scope: undefined },
    { value: 'SECOND_INCOME', label: '2-й доход', scope: 'SECOND_INCOME' },
    { value: 'MONTHS:3', label: '3 мес', scope: 'MONTHS:3' },
    { value: 'MONTHS:6', label: '6 мес', scope: 'MONTHS:6' },
] as const;
type Period = (typeof PERIODS)[number]['value'];
type View = 'land' | 'cells' | 'months';

const num = (n: number) => Math.round(n).toLocaleString('ru-RU');
/**
 * Ширина плитки: на телефоне — по содержимому. Поровну три плитки по 111 px не вмещают «459 900 ₽» (нужно 70 px из 68)
 * и режут сумму многоточием; плитке «впритык» столько не нужно, лишнее достаётся суммам. На 1440 — поровну.
 */
const TILE_W = 'flex-auto lg:flex-1';
const CELL_SCALE = ['var(--sf-cell-1)', 'var(--sf-cell-2)', 'var(--sf-cell-3)', 'var(--sf-cell-4)', 'var(--sf-cell-5)'];

/** Кольцо самого низкого остатка — тот же знак, что на склоне. */
const LowRing = () => (
    <svg viewBox="0 0 18 18" aria-hidden="true"><circle cx="9" cy="9" r="5" fill="var(--sf-ring)" stroke="var(--sf-ring-rim)" strokeWidth="2" /></svg>
);

function Legend({ data, m, longModel, view }: { data: PocketResponse; m: LandscapeModel; longModel: LongChartModel | null; view: View }) {
    const sw = (bg: string, extra = '') => <span aria-hidden="true" className={cn('inline-block h-3 w-3 rounded-[3px]', extra)} style={{ background: bg }} />;
    const item = (key: string, mark: React.ReactNode, text: string) => <span key={key} className="flex items-center gap-1.5">{mark}{text}</span>;
    // У клеток вода — только у остатка по плану; пейзаж считает и слой «с обычными».
    const cellWater = view === 'cells' && buildCells(data.trajectory, data.horizon.endDate, data.minPoint.date)
        .weeks.some(w => w.days.some(d => d?.level === 'water'));
    const items = view === 'cells'
        ? [
            <span key="scale" className="flex items-center gap-1.5">меньше{CELL_SCALE.map(c => <span key={c}>{sw(c)}</span>)}больше</span>,
            item('today', sw('transparent', 'border-[1.8px] border-sf-ink'), 'сегодня'),
            cellWater && item('water', sw('var(--sf-water)'), 'ниже нуля — вода'),
        ]
        : view === 'months'
            ? [
                item('slope', sw('var(--sf-slope)'), 'остаток'),
                longModel?.usualLinePath && item('usual', sw('var(--sf-usual)'), 'с обычными тратами'),
                data.buffer > 0 && item('mist', sw('var(--sf-mist)', 'border border-dashed border-sf-muted'), 'ниже НЗ — туман'),
                longModel?.water && item('water', sw('linear-gradient(180deg,var(--sf-water),var(--sf-water-deep))'), 'ниже нуля — вода'),
                item('low', <span className="inline-flex h-3.5 w-3.5"><LowRing /></span>, 'самый низкий'),
                longModel?.end && item('end', <span aria-hidden="true" className="h-2.5 w-2.5 rounded-full bg-sf-accent" />, 'конец срока'),
            ]
            : [
                item('slope', sw('var(--sf-slope)'), 'остаток'),
                m.usualPath && item('usual', sw('var(--sf-usual)'), 'с обычными тратами'),
                data.buffer > 0 && item('mist', sw('var(--sf-mist)', 'border border-dashed border-sf-muted'), 'ниже НЗ — туман'),
                m.water && item('water', sw('linear-gradient(180deg,var(--sf-water),var(--sf-water-deep))'), 'ниже нуля — вода'),
                (m.sun || m.smallSuns.length > 0) && item('sun', <span aria-hidden="true" className="h-2.5 w-2.5 rounded-full" style={{ background: 'var(--sf-orb)' }} />, 'доход'),
                m.hazeX != null && item('haze', sw('var(--sf-chip)'), 'после срока — дымка'),
            ];
    return <div className="mt-2.5 flex flex-wrap items-center gap-x-4 gap-y-1.5 text-sf-label text-sf-muted">{items}</div>;
}

/**
 * «Сегодня» (срез 2; доски Zh2-390, Zh2-1440-7t и состояния S2-*, Zh2-G7*): число на небе, плитки, пейзаж или клетки,
 * календарь с периодами, «Из чего число». Данные — прежние: `GET /pocket` выбранного периода и сторож до 2-го дохода.
 * Справки, кнопки примерки, списков плана и записей здесь нет: строки впереди — в «Журнале», примерка — в «Целях»
 * (сторож — today.test.tsx).
 */
export default function Today({ refreshSignal }: { refreshSignal?: number }) {
    const navigate = useNavigate();
    const [periodState, setPeriodState] = useState<TodayPeriodState<Period>>({
        period: 'NEXT', data: null, loadFailed: false, ready: false,
    });
    const { period, data, loadFailed, ready } = periodState;
    const [manualView, setManualView] = useState<View | null>(null);
    // Сторож (ANO-14 §5) смотрит до 2-го дохода при любом периоде; сбой не стирает показанное предупреждение.
    const [watchdog, setWatchdog] = useState<PocketResponse | null>(null);
    const [watchdogFailed, setWatchdogFailed] = useState(false);
    const [lastVisit, setLastVisit] = useState<string | null>(null);
    const [day, setDay] = useState<string | null>(null);
    const [daySource, setDaySource] = useState<'chart' | 'months'>('chart');
    const dayTriggerRef = useRef<HTMLElement | null>(null);
    const [tightOpen, setTightOpen] = useState(false);
    const [sheet, setSheet] = useState<'nz' | 'usual' | null>(null);
    const [guard] = useState(() => new QuickCloseGuard());
    const [reads] = useState(() => new LatestRequests());
    const [, guardChanged] = useReducer((n: number) => n + 1, 0);
    const [markFailed, setMarkFailed] = useState<string | null>(null);
    const [loader] = useState(() => createTodayPeriodLoader({
        initialPeriod: 'NEXT' as Period,
        scopeOf: p => PERIODS.find(item => item.value === p)!.scope,
        fetcher: fetchPocket,
        onState: setPeriodState,
        hooks: {
            beforeRead: () => guard.readStarted(),
            onSuccess: (ticket, p) => {
                // Ни сверки, ни строк впереди — первый вход (срез 2, п. 11): пустого «Сегодня» нет.
                if (needsFirstEntry(p)) { navigate('/start', { replace: true }); return false; }
                guard.readSucceeded(ticket);
                guardChanged();
            },
            onError: ticket => {
                guard.readFailed(ticket);
                guardChanged();
            },
        },
    }));
    // Подсказки первого дня (п. 12): закрытые и выключатель — на сервере; не пришли — подсказок нет.
    const [hints, setHints] = useState<HintsSettings | null>(null);
    useEffect(() => { loadHints().then(setHints).catch(() => setHints(null)); }, []);
    const changeHints = (next: HintsSettings) => { setHints(next); saveHints(next); };

    const loadWatchdog = useCallback(() => {
        const watchdogReq = reads.start('watchdog');
        fetchPocket('SECOND_INCOME')
            .then(w => {
                if (!reads.isLatest('watchdog', watchdogReq)) return;
                setWatchdog(w); setWatchdogFailed(false);
            })
            .catch(() => {
                if (!reads.isLatest('watchdog', watchdogReq)) return;
                setWatchdogFailed(true);
            });
    }, [reads]);

    const load = useCallback(() => {
        void loader.reload();
        loadWatchdog();
    }, [loader, loadWatchdog]);

    useEffect(() => { load(); }, [load]);
    useEffect(() => { if (refreshSignal) load(); }, [refreshSignal, load]);
    // Срез 1: удачная запись любым экраном и листом шлёт CHANGED — число, пейзаж и сторож перечитываются.
    useEffect(() => {
        window.addEventListener(CHANGED, load);
        return () => window.removeEventListener(CHANGED, load);
    }, [load]);
    useEffect(() => { fetchMe().then(me => setLastVisit(me.lastVisit)).catch(() => setLastVisit(null)); }, []);
    // ANO-102 (опись № 16): вернулся из фона в другой день по календарю сервера — перечитать визит и число.
    const shownOn = useRef(serverTodayIso(new Date()));
    useEffect(() => {
        const resume = () => {
            const today = serverTodayIso(new Date());
            if (document.visibilityState !== 'visible' || today === shownOn.current) return;
            shownOn.current = today;
            fetchMe().then(me => setLastVisit(me.lastVisit)).catch(() => setLastVisit(null));
            load();
        };
        document.addEventListener('visibilitychange', resume);
        return () => document.removeEventListener('visibilitychange', resume);
    }, [load]);

    const choosePeriod = (v: string) => {
        dayTriggerRef.current = null;
        setManualView(null); setDay(null); setDaySource('chart'); setTightOpen(false);
        void loader.select(v as Period);
        loadWatchdog();
    };
    const openChartDay = (d: string) => {
        dayTriggerRef.current = null;
        setDaySource('chart');
        setDay(d);
    };
    const openMonthDay = (d: string) => {
        dayTriggerRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        setDaySource('months');
        setDay(d);
    };
    const closeDay = () => {
        const trigger = daySource === 'months' ? dayTriggerRef.current : null;
        dayTriggerRef.current = null;
        setDay(null);
        if (trigger?.isConnected) requestAnimationFrame(() => trigger.focus({ preventScroll: true }));
    };

    // Кружок «Отметить оплату» у прошедших броней — правило и занятость журнала (quickClose, QuickCloseGuard).
    // «Не было» (решение 73, п. 6) — та же занятость: бронь держится, пока число не перечитано.
    const closeOverdue = (id: string, run: () => Promise<unknown>, failText: (err: unknown) => string) => {
        if (!guard.begin(id)) return;
        setMarkFailed(null);
        guardChanged();
        run().then(
            () => { guard.wrote(id); guardChanged(); load(); },
            err => { console.error(err); guard.failed(id); setMarkFailed(failText(err)); guardChanged(); },
        );
    };
    const markPaid = (u: UpcomingItem, d: QuickClose) => {
        if (d.kind === 'askDate') { navigate(`/budget?date=${u.date}`); return; }
        if (d.kind !== 'tap' || u.id == null) return;
        const id = u.id;
        closeOverdue(id, () => createLinkedFact(guard.attempts, id, { date: d.date, factAmount: d.amount }),
            () => 'Оплата не отметилась — попробуй ещё раз');
    };
    // То же, что «Пропустить» у серии и «Удалить этот платёж» в карточке брони: деньги освобождаются без сверки.
    // Бронь, оплаченную частью, сервер не снимает (409): повтор не поможет — сказать, что делать.
    const skipOverdue = (u: UpcomingItem) => {
        if (u.id == null) return;
        const id = u.id;
        closeOverdue(id, () => deleteEvent(id, 'THIS'), err => err instanceof ApiError && err.status === 409
            ? 'К этой брони уже есть запись — поправь её сумму в журнале'
            : 'Платёж не снялся — попробуй ещё раз');
    };

    const profile = profileLink('plain', '-mr-2.5 lg:hidden');
    if (!data) {
        return (
            <div>
                <section className="bg-[linear-gradient(180deg,var(--sf-sky-top)_0%,var(--sf-sky-bottom)_100%)] pb-10">
                    <div className="mx-auto flex h-11 max-w-[1180px] items-center justify-between px-sf-gutter">
                        <span className="text-sf-control text-sf-muted">{loadFailed ? 'Не удалось загрузить свободные деньги' : 'Загрузка…'}</span>
                        {profile}
                    </div>
                    {loadFailed && <div className="mx-auto max-w-[1180px] px-sf-gutter"><Button size="s" onClick={load}>Повторить</Button></div>}
                </section>
                {ready && (
                    <section className="relative -mt-6 rounded-t-[28px] bg-sf-page lg:-mt-7 lg:rounded-t-[32px]">
                        <div className="mx-auto flex max-w-[1180px] flex-col px-sf-gutter pb-6 pt-4 lg:pt-6">
                            <Choices name="period" label="Период" look="chip" size="control" value={period} onChange={choosePeriod}
                                options={PERIODS.map(p => ({ value: p.value, label: p.label }))} />
                        </div>
                    </section>
                )}
            </div>
        );
    }

    const gap = buildGapMode(data);
    const horizonSummary = buildHorizonSummary(data);
    const watch = watchdogView(watchdog, data);
    // «Впритык» на плитке — только когда день на графике: за краем срок «как обычно» не задет.
    const alert = withoutSameGap(buildWatchdogAlert(watchdog, data.horizon.endDate), data);
    const tiles = buildTodayTiles(data, alert && !alert.beyondChart ? alert : null);
    const isLongPeriod = period.startsWith('MONTHS');
    const view: View = manualView ?? (isLongPeriod ? 'months' : 'land');
    const wideModel = buildLandscape(data, 'wide');
    const narrowModel = buildLandscape(data, 'narrow');
    const wideLongModel = view === 'months' ? buildLongChart(data, 'wide') : null;
    const narrowLongModel = view === 'months' ? buildLongChart(data, 'narrow') : null;
    // В «По месяцам» лист дня ограничен строго выбранным сроком (без хвоста §3.9); старые виды и короткие сроки не меняются.
    const daySheetData = view === 'months' ? { ...data, trajectory: termTrajectory(data) } : data;
    const breakHint = buildBreakHint(lastVisit, data.checkpointDate, serverTodayIso(new Date()));
    // Плашка об обычных тратах — от числа, а не от выключателя подсказок (ANO-252).
    const { hints: shown, noUsual } = firstDay(data, hints, view);
    /** Пузырь подсказки на месте доски S2-P1 (390) или S2-P-1440. */
    const bubble = (id: HintId, text: string, arrow: 'up' | 'down' | 'left', arrowClass: string, className: string) => (
        <DayHint id={id} shown={shown} settings={hints} onChange={changeHints}
            text={text} arrow={arrow} arrowClass={arrowClass} className={className} />
    );
    const selected = day && daySheetData.trajectory.some(t => t.date === day) ? day : null;
    const dayX = selected
        ? view === 'months' && wideLongModel
            ? ((wideLongModel.points.find(p => p.date === selected)?.x ?? wideLongModel.w / 2) / wideLongModel.w) * 100
            : (wideModel.points.find(p => p.date === selected)!.x / wideModel.w) * 100
        : 50;
    const overlay = (m: LandscapeModel) => watch?.kind === 'dot'
        ? <TightDot m={m} date={watch.date} lines={watch.lines} open={tightOpen} onToggle={() => setTightOpen(v => !v)} />
        : null;
    const drivenBy = gap && data.minPoint.drivenBy ? `В этот день — «${data.minPoint.drivenBy}». ` : '';
    const noUsualPlate = noUsual && (
        <Plate className="flex gap-3" data-plate="no-usual">
            <span className="mt-0.5 flex shrink-0 text-sf-kind-ozh"><ShoppingBag size={22} strokeWidth={1.7} aria-hidden="true" /></span>
            <div className="flex flex-1 flex-col gap-1">
                <span className="text-sf-body font-semibold">Обычных трат в плане нет</span>
                <span className="text-sf-note">Число выше, чем будет на деле: продукты, транспорт, кафе ещё не вычтены.</span>
                <Button variant="soft" size="s" className="mt-1 self-start" onClick={() => setSheet('usual')}>Добавить</Button>
            </div>
        </Plate>
    );
    const why = (size: 'narrow' | 'wide') => (
        <WhyPlate data={data} size={size} onNz={() => setSheet('nz')} onReanchor={openUpdateBalances}
            overdue={{ busy: id => guard.held(id), onMark: markPaid, onSkip: skipOverdue }} aside={size === 'wide' ? noUsualPlate : undefined} />
    );

    return (
        <div>
            <section className="relative bg-[linear-gradient(180deg,var(--sf-sky-top)_0%,var(--sf-sky-mid)_52%,var(--sf-sky-bottom)_100%)]">
                <div className="relative mx-auto flex max-w-[1180px] flex-col px-sf-gutter lg:pt-1">
                    {/* «+» на 1440 — «Записать» в полосе разделов над экраном: пузырь под ней, уголок вверх. */}
                    {bubble('plus', PLUS_HINT, 'up', 'right-[84px]', 'hidden lg:block right-[calc(var(--sf-gutter)+20px)] top-2 w-[270px]')}
                    <div className="flex h-11 items-center justify-between">
                        <span className="text-sf-control text-sf-muted lg:text-sf-body">
                            {gap ? gap.lead : `Свободно до ${fmtDayShort(data.horizon.endDate)}`}
                        </span>
                        {profile}
                    </div>
                    <div className="relative flex self-start">
                        <Money value={num(gap ? gap.shortfall : data.pocket)} className="lg:text-[104px]" />
                        {bubble('number', numberHint(data), 'left', 'top-[30px]', 'hidden lg:block left-full top-[18px] ml-[68px] w-[280px]')}
                    </div>
                    {gap && <p className="mt-2.5 text-sf-note text-sf-muted">{drivenBy}{gap.subline}</p>}
                    {(horizonSummary.horizonNote || horizonSummary.endBalance) && (
                        <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-sf-note text-sf-muted lg:max-w-[660px]" data-horizon-summary>
                            {horizonSummary.horizonNote && <span data-horizon-date>{horizonSummary.horizonNote}</span>}
                            {horizonSummary.endBalance && (
                                <span data-horizon-balance>
                                    {horizonSummary.endBalance.label} —{' '}
                                    <span className="font-medium tabular-nums text-sf-ink">{horizonSummary.endBalance.amount}</span>
                                </span>
                            )}
                        </div>
                    )}
                    <div className="relative mt-3.5 flex gap-2 lg:mt-5 lg:max-w-[660px] lg:gap-2.5">
                        {bubble('number', numberHint(data), 'up', 'left-7', 'left-0 top-full mt-2.5 w-[226px] lg:hidden')}
                        {tiles.map(t => t.key === 'cards'
                            ? <Tile key={t.key} className={TILE_W} icon={<CreditCard strokeWidth={1.7} />} value={t.value}
                                caption={<><RefreshCw strokeWidth={2.4} />{t.caption}</>} onClick={openUpdateBalances}
                                aria-label={cardsTileLabel(data)} />
                            : <Tile key={t.key} className={cn(TILE_W, t.tight && 'bg-sf-plate')}
                                icon={t.key === 'usual' ? <ShoppingBag strokeWidth={1.7} /> : <LowRing />}
                                value={<><span className="sr-only">{t.sr} </span>{t.value}</>} caption={t.caption} />)}
                    </div>
                    {breakHint && (
                        <button type="button" onClick={openUpdateBalances}
                            className="mt-2.5 flex min-h-[44px] items-center gap-2.5 rounded-sf-field bg-sf-plate px-3 py-2 text-left text-sf-note lg:max-w-[660px]">
                            <RefreshCw size={16} className="shrink-0 text-sf-kind-ozh" aria-hidden="true" />
                            <span className="flex-1">{breakHint}</span>
                            <ChevronRight size={16} aria-hidden="true" />
                        </button>
                    )}
                </div>
                {view === 'land'
                    ? <>
                        <div className="relative lg:hidden">
                            <Landscape data={data} size="narrow" selectedDate={selected} onDay={openChartDay} overlay={overlay} />
                            {bubble('slope', SLOPE_HINT, 'up', 'left-10', 'right-4 top-[46%] w-[210px]')}
                        </div>
                        <div className="relative hidden lg:block">
                            <Landscape data={data} size="wide" selectedDate={selected} onDay={openChartDay} overlay={overlay} />
                            {bubble('slope', SLOPE_HINT, 'up', 'left-10', 'left-[36%] top-[57%] w-[280px]')}
                            {selected && <DaySheet data={daySheetData} date={selected} size="wide" xPct={dayX} onDate={setDay} onClose={closeDay} />}
                        </div>
                    </>
                    : view === 'months'
                        ? <div className="mx-auto max-w-[1180px] px-sf-gutter pb-10 pt-3">
                            <div className="lg:hidden"><LongHorizonChart data={data} size="narrow" model={narrowLongModel!} selectedDate={selected} onDay={openChartDay} /></div>
                            <div className="relative hidden lg:block">
                                <LongHorizonChart data={data} size="wide" model={wideLongModel!} selectedDate={selected} onDay={openChartDay} />
                                {selected && daySource === 'chart' && (
                                    <DaySheet data={daySheetData} date={selected} size="wide" xPct={dayX} onDate={setDay} onClose={closeDay} />
                                )}
                            </div>
                        </div>
                        : <div className="mx-auto max-w-[1180px] px-sf-gutter pb-10 pt-4">
                            <div className="lg:hidden"><Cells data={data} size="narrow" onDay={openChartDay} /></div>
                            <div className="relative hidden lg:block">
                                <Cells data={data} size="wide" onDay={openChartDay} />
                                {selected && <DaySheet data={daySheetData} date={selected} size="wide" xPct={50} onDate={setDay} onClose={closeDay} />}
                            </div>
                        </div>}
            </section>

            <section className="relative -mt-6 rounded-t-[28px] bg-sf-page lg:-mt-7 lg:rounded-t-[32px]">
                <div className="mx-auto flex max-w-[1180px] flex-col px-sf-gutter pb-6 pt-4 lg:pt-6">
                    {watch?.kind === 'plate' && (
                        <div className="mb-3.5"><WatchdogPlate view={watch} onShowSecond={() => choosePeriod('SECOND_INCOME')} /></div>
                    )}
                    {gap && gap.movable.length > 0 && (
                        <div className="mb-3.5"><MovePlate gap={gap} horizonEnd={data.horizon.endDate} onReanchor={openUpdateBalances} /></div>
                    )}
                    {noUsual && <div className="mb-3.5 lg:hidden">{noUsualPlate}</div>}
                    <div className="flex flex-col gap-2.5 lg:flex-row lg:items-center lg:gap-7">
                        <div className="flex min-h-[44px] items-center justify-between gap-3 lg:contents">
                            <div className="flex min-w-0 flex-col">
                                <span className="text-[16px] font-semibold leading-tight lg:text-[17px]">Кассовый календарь</span>
                                <span className="text-sf-label text-sf-muted">остаток по дням</span>
                            </div>
                            <Choices name="calendar-view" label="Вид календаря" value={view} onChange={v => { setManualView(v as View); setDaySource('chart'); }}
                                className={cn(isLongPeriod ? 'w-[132px]' : 'w-[92px]', 'shrink-0 lg:order-last lg:ml-auto')}
                                options={[
                                    ...(isLongPeriod ? [{
                                        value: 'months',
                                        label: <><CalendarRange size={20} strokeWidth={1.7} aria-hidden="true" /><span className="sr-only">По месяцам</span></>,
                                    }] : []),
                                    { value: 'land', label: <><Mountain size={20} strokeWidth={1.7} aria-hidden="true" /><span className="sr-only">Пейзажем</span></> },
                                    { value: 'cells', label: <><LayoutGrid size={20} strokeWidth={1.7} aria-hidden="true" /><span className="sr-only">Клетками по дням</span></> },
                                ]} />
                        </div>
                        <Choices name="period" label="Период" look="chip" size="control" value={period} onChange={choosePeriod}
                            options={PERIODS.map(p => ({ value: p.value, label: p.label }))} />
                    </div>
                    <Legend data={data} m={narrowModel} longModel={narrowLongModel} view={view} />
                    <span className="mt-0.5 text-sf-label text-sf-muted">
                        {view === 'months'
                            ? 'Нажми на день на графике или раскрой месяц — что в этот день придёт и уйдёт.'
                            : watch?.kind === 'dot' && view === 'land'
                                ? 'Нажми на точку — где может не хватить. На день — что в нём.'
                                : 'Нажми на день — что в этот день придёт и уйдёт.'}
                    </span>
                    {view === 'months' && (
                        <LongHorizonMonths key={data.horizon.endDate} data={data} selectedDate={selected} onDay={openMonthDay} />
                    )}
                    <div className="mt-3 lg:mt-[18px]">
                        <div className="lg:hidden">{why('narrow')}</div>
                        <div className="hidden lg:block">{why('wide')}</div>
                    </div>
                    {loadFailed && (
                        <p role="alert" className="mt-2 text-sf-label text-sf-muted">
                            Не удалось обновить прогноз —{' '}
                            <button type="button" onClick={load} className="underline underline-offset-2">повторить</button>
                        </p>
                    )}
                    {markFailed && <p role="alert" className="mt-2 text-sf-label text-sf-muted">{markFailed}</p>}
                    {watchdogFailed && !watchdog && (
                        <p className="mt-3 text-center text-sf-label text-sf-muted">Не удалось проверить кассовый разрыв — обнови страницу</p>
                    )}
                </div>
            </section>

            {/* «+» на телефоне — в капсуле снизу: пузырь над ней, уголок вниз. */}
            {bubble('plus', PLUS_HINT, 'down', 'left-[112px]', 'fixed bottom-[92px] left-1/2 z-40 -ml-[118px] w-[236px] lg:hidden')}
            {selected && <DaySheet data={daySheetData} date={selected} size="narrow" onDate={setDay} onClose={closeDay} />}
            {selected && view === 'months' && daySource === 'months' && (
                <DaySheet data={daySheetData} date={selected} size="wide" floating onDate={setDay} onClose={closeDay} />
            )}
            <NzSheet open={sheet === 'nz'} onOpenChange={o => setSheet(o ? 'nz' : null)} onSuccess={load} />
            <Dialog open={sheet === 'usual'} onOpenChange={o => setSheet(o ? 'usual' : null)}>
                <DialogContent>
                    <DialogTitle className="sr-only">Обычные траты</DialogTitle>
                    {sheet === 'usual' && <UsualSpendingForm data={data} onDone={() => { setSheet(null); load(); }} />}
                </DialogContent>
            </Dialog>
        </div>
    );
}
