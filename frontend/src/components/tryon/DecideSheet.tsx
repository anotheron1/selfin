import { useEffect, useRef, useState } from 'react';
import { Button, Choices } from '@/ds';
import { cn } from '@/lib/utils';
import FormSheet from '../FormSheet';
import { AmountInput, amountValue } from '../ui/amount-input';
import TryOnChart from './TryOnChart';
import ZoneSlider from './ZoneSlider';
import { fetchPocket, fixSandboxItem, postPocketSandbox } from '../../api';
import { fmtDayShort, fmtNum } from '../../lib/format';
import { ruPlural } from '../../lib/plural';
import { sameRef } from '../../lib/sandboxMath';
import {
    addDays, amountLimit, amountText, annuity, cumOn, dateFits, dateFull, decide, defaultWay, nextMonthDay, onceCum, paydayOf, saveDate, saveText,
    stop, totalText, whenChip, whenLimits, whenOptions, whenText, without, type Way,
} from '../../lib/tryOn';
import { writeFailure } from '../../lib/writeFailure';
import type { SandboxItem, SandboxRequest, SandboxResponse, SandboxTryOn } from '../../types/api';

/** Когда — с завтра до полугода (п. 13). */
const WHEN_DAYS = 182;
const TERMS = ['3', '6', '12', '24'] as const;
const WAYS = [
    { value: 'ONCE', label: 'Разом' },
    { value: 'SAVE', label: 'Копить' },
    { value: 'PARTS', label: 'Частями' },
];

/** Месяцев от сегодня до даты — как `SandboxLayout.maxStretchMonths`. */
const monthsTo = (today: string, date: string) =>
    (Number(date.slice(0, 4)) - Number(today.slice(0, 4))) * 12 + Number(date.slice(5, 7)) - Number(today.slice(5, 7));

/** Параметры примерки строки по способу — то, что уходит в `/pocket/sandbox` и в черновик. */
export function tryOnOf(item: SandboxItem, way: Way, amount: number, date: string, months: number, rate: number, term: number,
    today: string): SandboxTryOn | null {
    if (!(amount > 0)) return null;
    if (way === 'SAVE') return { ref: item.ref, amount, date: saveDate(today, months), stretchMonths: months };
    if (!date) return null;
    return way === 'PARTS'
        ? { ref: item.ref, amount, date, stretchMonths: 0, creditRate: rate, creditTermMonths: term }
        : { ref: item.ref, amount, date, stretchMonths: 0 };
}

function TermChips({ name, label, value, max, onChange }: { name: string; label: string; value: number; max: number; onChange: (n: number) => void }) {
    const own = !TERMS.includes(String(value) as typeof TERMS[number]);
    const [raw, setRaw] = useState(own ? String(value) : '');
    const n = Number(raw);
    const bad = raw !== '' && !(Number.isInteger(n) && n >= 1 && n <= max);
    return (
        <div className="flex flex-wrap items-center gap-1.5">
            <Choices name={name} label={label} look="chip" value={own ? 'own' : String(value)}
                options={[...TERMS.map(t => ({ value: t, label: t === '12' ? '12 мес' : t })), { value: 'own', label: 'своё' }]}
                onChange={v => { if (v === 'own') setRaw(String(value)); else { setRaw(''); onChange(Number(v)); } }} />
            {own || raw !== ''
                ? <input inputMode="numeric" aria-label={`${label}, мес.`} value={raw} placeholder="мес." aria-invalid={bad || undefined}
                    title={bad ? `от 1 до ${max}` : undefined}
                    onChange={e => { setRaw(e.target.value); const n = Number(e.target.value); if (Number.isInteger(n) && n >= 1 && n <= max) onChange(n); }}
                    className={cn('h-sf-chip w-16 rounded-sf-pill bg-sf-plate px-3 text-center text-sf-note outline-none', bad && 'shadow-[inset_0_0_0_2px_var(--sf-error)]')} />
                : null}
            {bad && <span className="text-sf-label text-sf-error">от 1 до {max}</span>}
        </div>
    );
}

/**
 * Лист «Решить» (срез 6, пп. 13–16; S6-PD2, S6-PD2B, S6-PD3, S6-PD): график со всем примеренным, «Сколько» и «Когда»
 * ползунками с зонами, способ «Разом · Копить · Частями», итог строкой и «В план» — одной записью (`fix` со способом).
 * Ручка, строки и итог — сразу; график — сразу масштабом дельты строки, ответ бэка уточняет его через 200 мс, опоздавший
 * не применяется (ANO-111). На 1440 — окном посередине.
 */
export default function DecideSheet({ item, tried, params, page, request, today, was, onParams, onFixed, onDismiss, onDelete, onClose }: {
    item: SandboxItem;
    /** Хотелка примерена — её подкрутка идёт в черновик. */
    tried: boolean;
    params: SandboxTryOn | null;
    page: SandboxResponse;
    /** Запрос страницы: всё примеренное и срок. */
    request: SandboxRequest;
    today: string;
    /** «Свободно» до конца срока как сейчас — «было» итога. */
    was: number;
    onParams: (p: SandboxTryOn) => void;
    onFixed: () => void;
    onDismiss: () => void;
    onDelete: () => void;
    onClose: () => void;
}) {
    const tomorrow = addDays(today, 1);
    const last = addDays(tomorrow, WHEN_DAYS);
    const [way, setWay] = useState<Way>(() => defaultWay(item, params));
    const [amount, setAmount] = useState(() => params?.amount ?? item.amount ?? 0);
    const [date, setDate] = useState(() => {
        const d = (params?.stretchMonths ?? 0) >= 1 ? item.date : params?.date || item.date;
        return d && d > today ? d : '';
    });
    const [months, setMonths] = useState(() => {
        const s = params?.stretchMonths ?? item.stretchMonthsDefault ?? 0;
        return Math.min(60, s >= 1 ? s : item.date && item.date > today ? Math.max(1, monthsTo(today, item.date)) : 3);
    });
    // «после зарплаты» — день ближайшего дохода, как срок «До дохода» на «Сегодня» (S6-PD); не пришёл — чипа нет.
    const [payday, setPayday] = useState<string | null>(null);
    useEffect(() => { fetchPocket().then(p => setPayday(paydayOf(p, tomorrow))).catch(() => setPayday(null)); }, [tomorrow]);
    const [exact, setExact] = useState(false);
    // Набранное в поле даты, пока это ещё не дата листа: Chrome на компьютере шлёт год по цифре — «0002-01-15» (ревью).
    const [typedDate, setTypedDate] = useState<string | null>(null);
    // Полная дата вне срока так и стоит в поле, с пределами рядом, и «В план» ждёт: прежняя дата молча не уходит (ревью
    // Gemini на #284). Помечена, только когда поле оставили: «2» на пути к «25» не мигает.
    const [leftDate, setLeftDate] = useState(false);
    const badDate = typedDate != null && leftDate;
    const [term, setTerm] = useState(() => params?.creditTermMonths ?? item.creditTermMonths ?? 12);
    const [rateRaw, setRateRaw] = useState(() => String(params?.creditRate ?? item.creditRate ?? 0).replace('.', ','));
    const rate = Number(rateRaw.replace(',', '.').replace(/\s|%/g, ''));
    const rateOk = rateRaw.trim() !== '' && Number.isFinite(rate) && rate >= 0 && rate <= 99.99;
    const [editing, setEditing] = useState(false);
    const [raw, setRaw] = useState('');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);

    const mine = tryOnOf(item, way, amount, date, months, rateOk ? rate : 0, term, today);
    const key = mine ? JSON.stringify({ ...mine, amount: 0 }) : null;

    // Ответ бэка — после паузы 200 мс; опоздавший не применяется (ANO-111).
    const [resp, setResp] = useState<{ key: string; amount: number; data: SandboxResponse } | null>(null);
    const [failed, setFailed] = useState<string | null>(null);
    const seq = useRef(0);
    const mineJson = mine ? JSON.stringify(mine) : null;
    useEffect(() => {
        if (!mineJson || !key) return;
        const body: SandboxRequest = {
            ...request,
            tryOn: [...request.tryOn.filter(t => !sameRef(t.ref, item.ref)), JSON.parse(mineJson) as SandboxTryOn],
        };
        const n = ++seq.current;
        const t = setTimeout(() => {
            postPocketSandbox(body)
                .then(data => { if (n === seq.current) { setResp({ key, amount: (JSON.parse(mineJson) as SandboxTryOn).amount, data }); setFailed(null); } })
                .catch(() => { if (n === seq.current) setFailed(key); });
        }, 200);
        return () => clearTimeout(t);
    }, [mineJson, key, request, item.ref]);

    // Черновик примеренной хотелки — то, что на листе.
    // Только после действия на листе: открыть и закрыть — черновик тот же (ревью).
    const opened = useRef(mineJson);
    const touched = useRef(false);
    useEffect(() => {
        if (mineJson !== opened.current) touched.current = true;
        if (tried && mineJson && touched.current) onParams(JSON.parse(mineJson) as SandboxTryOn);
    }, [tried, mineJson]);   // eslint-disable-line react-hooks/exhaustive-deps

    const src = resp?.data ?? page;
    const traj = src.fitted.trajectory;
    const dates = traj.map(p => p.date);
    const end = src.fitted.horizon.endDate;
    const buffer = Number(src.fitted.buffer);
    const own = src.itemDeltas.find(d => sameRef(d.ref, item.ref));
    const rest = without(traj.map(p => Number(p.balance)), cumOn(dates, own?.days ?? []));
    // Дельта на 1 ₽: «Разом» — сразу из суммы и даты; «Копить» и «Частями» — из ответа бэка на те же способ и сроки.
    const unit = way === 'ONCE'
        ? (date ? onceCum(dates, 1, date) : dates.map(() => 0))
        : resp && resp.key === key && own && resp.amount > 0
            ? cumOn(dates, own.days).map(c => c / resp.amount)
            : dates.map(() => 0);
    // «Копить» и «Частями» без ответа на этот способ — дельты нет: не «влезает даром», а «считаю» или «не посчиталось».
    const known = way === 'ONCE' || resp?.key === key;
    const pendingText = failed === key ? 'Не посчиталось — проверь связь. «В план» запишет и так.' : 'Считаю…';
    const v = decide({ dates, rest, unit, end, buffer, amount, date: way === 'ONCE' && date ? date : null, tomorrow });
    const lim = amountLimit(item.amount, was);
    const sliderMax = Math.max(lim.limit, amount, 1000);
    const shown = dates.flatMap((d, i) => (d <= end ? [i] : []));
    const dayIndex = (d: string) => Math.round((Date.parse(d) - Date.parse(tomorrow)) / 86_400_000);

    const pay = annuity(amount, rateOk ? rate : 0, term);
    const firstPay = date ? nextMonthDay(date) : null;
    const canFix = amount > 0 && (way === 'SAVE' ? months >= 1 && months <= 60 : !!date && typedDate == null) && (way !== 'PARTS' || rateOk);

    const commitRaw = () => {
        const n = amountValue(raw);
        if (n != null && n > 0) setAmount(n);
        setEditing(false);
    };

    const fix = async () => {
        setBusy(true);
        setError(null);
        try {
            await fixSandboxItem(item.ref.id, {
                sourceKind: item.kind as 'WISHLIST' | 'SAVINGS' | 'CREDIT',
                amount,
                date: way === 'SAVE' ? saveDate(today, months) : date,
                stretchMonths: way === 'SAVE' ? months : 0,
                creditRate: way === 'PARTS' ? rate : null,
                creditTermMonths: way === 'PARTS' ? term : null,
                method: way,
            });
            onFixed();
        } catch (e) {
            setError(writeFailure(e));
        } finally {
            setBusy(false);
        }
    };

    return (
        <FormSheet label={`Решить «${item.name}»`} onClose={onClose} focusSheet>
            <div className="flex items-baseline justify-between gap-3 pr-8">
                <span className="text-[20px] font-semibold leading-tight">{item.name}</span>
                <span className="shrink-0 text-sf-label text-sf-muted">{tried ? 'хотелка · примерена' : 'хотелка'}</span>
            </div>

            {way !== 'PARTS' && known && (
                <div className="rounded-[18px] bg-sf-plate px-3 py-2.5">
                    <div className="flex flex-wrap justify-between gap-x-3 text-sf-label text-sf-muted">
                        <span>Остаток по дням до {fmtDayShort(end)}</span>
                        <span>пунктир — как сейчас · линия — со всем примеренным</span>
                    </div>
                    <TryOnChart dates={shown.map(i => dates[i])} base={shown.map(i => Number(src.baseline.trajectory[i]?.balance ?? rest[i]))}
                        fit={shown.map(i => v.balances[i])} label={`Остаток по дням с «${item.name}»`} />
                </div>
            )}

            <div className="flex flex-col gap-1">
                <div className="flex items-baseline justify-between gap-3">
                    <span className="text-sf-control">Сколько</span>
                    {editing ? (
                        <form onSubmit={e => { e.preventDefault(); commitRaw(); }} className="w-40">
                            <AmountInput value={raw} onChange={setRaw} autoFocus hidePreview aria-label="Сколько, ₽"
                                className="h-10 rounded-sf-field border-0 bg-sf-plate text-right text-sf-body" />
                        </form>
                    ) : (
                        <button type="button" aria-label="Сколько — ввести точно" onClick={() => { setRaw(String(amount)); setEditing(true); }}
                            className="whitespace-nowrap text-[26px] font-light tabular-nums">
                            {fmtNum(amount)}<span className="text-[.6em]"> ₽</span>
                        </button>
                    )}
                </div>
                {editing && <Button size="s" variant="text" className="self-end" onClick={commitRaw}>Готово</Button>}
                <ZoneSlider label="Сколько" min={0} max={sliderMax} step={sliderMax >= 20_000 ? 500 : 100} value={amount}
                    fit={known ? [0, v.max ?? sliderMax] : null} valueText={`${fmtNum(amount)} ₽`} onChange={n => { setEditing(false); setAmount(n); }} />
                <p className="text-sf-label leading-[1.4] text-sf-muted">{known ? amountText(v, amount, end, lim) : pendingText}</p>
            </div>

            {way !== 'SAVE' && (
                <div className="flex flex-col gap-1">
                    <div className="flex items-baseline justify-between gap-3">
                        <span className="text-sf-control">Когда</span>
                        <span className="text-sf-body font-semibold">{date ? fmtDayShort(date) : '—'}</span>
                    </div>
                    {/* Запасной ввод даты рядом с ползунком (S6-PD): чипы ставят ту же дату — ручка, зоны и строка от неё. */}
                    <div className="flex flex-wrap items-center gap-1.5">
                        <Choices name="decide-when" label="Когда" look="chip" value={whenChip(date, tomorrow, payday, exact)} options={whenOptions(payday)}
                            onChange={c => { setTypedDate(null); setExact(c === 'DATE'); if (c === 'NOW') setDate(tomorrow); else if (c === 'PAYDAY' && payday) setDate(payday); }} />
                        {exact && (
                            <input type="date" aria-label="Когда, дата" min={tomorrow} max={last} value={typedDate ?? date}
                                aria-invalid={badDate || undefined}
                                onChange={e => { const d = e.target.value; const ok = dateFits(d, date, tomorrow, last); setLeftDate(false); setTypedDate(ok ? null : d); if (ok) setDate(d); }}
                                onBlur={() => { if (typedDate && dateFull(typedDate)) setLeftDate(true); else setTypedDate(null); }}
                                className={cn('h-sf-chip rounded-sf-pill bg-sf-plate px-3 text-sf-note outline-none', badDate && 'shadow-[inset_0_0_0_2px_var(--sf-error)]')} />
                        )}
                        {badDate && <span className="text-sf-label text-sf-error">{whenLimits(today, tomorrow, last)}</span>}
                    </div>
                    <ZoneSlider label="Когда" min={0} max={WHEN_DAYS} value={date ? dayIndex(date) : -1} empty={!date}
                        fit={way === 'ONCE' && date && v.firstDay ? [Math.max(0, dayIndex(v.firstDay)), WHEN_DAYS] : null}
                        valueText={date ? fmtDayShort(date) : 'не выбрано'} onChange={n => { setTypedDate(null); setDate(addDays(tomorrow, n)); }} />
                    <p className="text-sf-label leading-[1.4] text-sf-muted">
                        {!date ? (badDate ? '' : 'Выбери, когда — без даты в план не записать.')
                            : way === 'ONCE' ? whenText(v, date, amount, end, tomorrow, last)
                                : stop(`Первый платёж — ${fmtDayShort(firstPay!)}`)}
                    </p>
                </div>
            )}

            <div className="flex flex-col gap-1.5">
                <span className="text-sf-control">Как платить</span>
                <Choices name="decide-way" label="Как платить" options={WAYS} value={way} onChange={w => setWay(w as Way)} />
            </div>

            {way === 'SAVE' && (
                <div className="flex flex-col gap-1.5">
                    <span className="text-sf-control">Срок</span>
                    <TermChips name="decide-months" label="Копить, месяцев" value={months} max={60} onChange={setMonths} />
                    <p className="text-sf-label leading-[1.4] text-sf-muted">
                        {amount > 0 ? `${stop(`Копить ${saveText(amount, months, today)}`)} В плане — цель на «Целях» с взносами.` : ''}
                    </p>
                </div>
            )}

            {way === 'PARTS' && (
                <>
                    <div className="flex flex-col gap-1.5">
                        <span className="text-sf-control">Срок</span>
                        <TermChips name="decide-term" label="Частями, месяцев" value={term} max={360} onChange={setTerm} />
                    </div>
                    <label className="flex items-center gap-3">
                        <span className="flex flex-1 flex-col">
                            <span className="text-sf-control">Ставка, % годовых</span>
                            <span className="text-sf-label text-sf-muted">0 — рассрочка, переплаты нет</span>
                        </span>
                        <input inputMode="decimal" value={rateRaw} onChange={e => setRateRaw(e.target.value)} aria-label="Ставка, % годовых"
                            aria-invalid={!rateOk || undefined}
                            className={cn('h-11 w-24 rounded-sf-field bg-sf-plate px-3 text-right text-sf-body outline-none', !rateOk && 'shadow-[inset_0_0_0_2px_var(--sf-error)]')} />
                    </label>
                    <div className="flex flex-col gap-1 rounded-[18px] bg-sf-plate px-3.5 py-3">
                        <div className="flex items-baseline justify-between gap-3">
                            <span className="text-sf-body">Платёж</span>
                            <span className="whitespace-nowrap text-[22px] font-light tabular-nums">{fmtNum(pay.monthly)} ₽<span className="text-sf-label"> в месяц</span></span>
                        </div>
                        <div className="flex items-baseline justify-between gap-3">
                            <span className="text-sf-body">Переплата</span>
                            <span className="whitespace-nowrap tabular-nums">{fmtNum(pay.overpay)} ₽</span>
                        </div>
                        <span className="text-sf-label leading-[1.4] text-sf-muted">
                            {term} {ruPlural(term, ['платёж', 'платежа', 'платежей'])}{firstPay ? ` с ${fmtDayShort(firstPay)}` : ''}, всего {fmtNum(pay.total)}.
                            {' '}Аннуитет — как считает банк; его график может разойтись на рубли.
                        </span>
                    </div>
                </>
            )}

            <p className="text-sf-note font-medium leading-[1.4]">
                {way === 'PARTS' && firstPay && firstPay > end && v.fits
                    ? `«Свободно» до ${fmtDayShort(end)} не изменится: ${stop(`первый платёж — ${fmtDayShort(firstPay)}`)} Дальше каждый месяц — на ${fmtNum(pay.monthly)} меньше.`
                    : known ? totalText(was, v, end) : pendingText}
            </p>
            {way === 'PARTS' && <p className="text-sf-label text-sf-muted">В плане — {term} {ruPlural(term, ['платёж', 'платежа', 'платежей'])} бронью, как у кредита сейчас.</p>}

            {error && <p className="text-sf-label text-sf-error">{error}</p>}
            <Button disabled={!canFix || busy} onClick={fix}>В план</Button>
            {!canFix && way !== 'SAVE' && !date && !badDate && <p className="-mt-1 text-center text-sf-label text-sf-muted">Выбери, когда</p>}
            <div className="flex justify-between">
                <Button variant="text" size="s" className="text-sf-ink" disabled={busy} onClick={onDismiss}>Отложить</Button>
                <Button variant="text" size="s" className="text-sf-ink" disabled={busy} onClick={onDelete}>Удалить</Button>
            </div>
        </FormSheet>
    );
}
