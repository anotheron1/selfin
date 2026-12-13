import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Check, ChevronDown, ChevronRight, Plus, Trash2, X } from 'lucide-react';
import { Button, Choices, IconButton, Money } from '@/ds';
import { cn } from '@/lib/utils';
import {
    createWishlistItem, deleteEvent, deleteFund, fetchFunds, fetchMe, fetchWishlistSimulation, postPocketSandbox,
    setEventWishlistStatus, setFundWishlistStatus,
} from '../api';
import type {
    FundMoney, HintsSettings, SandboxItem, SandboxRef, SandboxRequest, SandboxResponse, SandboxTryOn, TargetFund, WishlistItem,
    WishlistStatus,
} from '../types/api';
import { AmountInput, amountValue } from '../components/ui/amount-input';
import { DaySheet } from '../components/today/DaySheet';
import TryOnChart from '../components/tryon/TryOnChart';
import DecideSheet from '../components/tryon/DecideSheet';
import NewWishSheet from '../components/tryon/NewWishSheet';
import DeleteWishlistDialog from '../components/wishlist/DeleteWishlistDialog';
import DismissWishlistDialog from '../components/wishlist/DismissWishlistDialog';
import { dismissedNotice, dismissQuestion, withoutMade } from '../components/wishlist/wishlistUtils';
import { fmtDayShort, fmtNum } from '../lib/format';
import { serverTodayIso } from '../lib/factDate';
import { closeHint, firstTryOn, hideAllHints, loadHints, saveHints, TRYON_HINT } from '../lib/hints';
import { pocketResult } from '../lib/gapMode';
import { defaultTryOn, realizationScope, sameRef } from '../lib/sandboxMath';
import { differs, emptyState, forgetRef, loadSandbox, reconcile, saveSandbox, type SandboxState } from '../lib/sandboxStorage';
import { addDays, decidedLine, requestTry, wishLine } from '../lib/tryOn';
import { triedLabel } from '../lib/years';
import { asksWhereMoney, attempt, deleteTogether, dismissFailure, LOAD_FAILED, writeFailure, type Deletable } from '../lib/writeFailure';

/**
 * «Примерить покупку» (срез 6, пп. 10–18; S6-PA, на 1440 — S6-X2; новый человек — S6-PE): ответ двумя числами и график
 * по дням, хотелки кружком, нажал на строку — «Решить». Черновик примерки — в браузере, свой у каждого (`sandboxStorage`),
 * сверяется с бэком. «Что с капиталом» ушло в «На годы вперёд» (п. 18). Опись П1–П26 — в спеке.
 */

const SCOPES = [
    { value: 'NEXT', label: 'До дохода' },
    { value: 'SECOND_INCOME', label: '2-й доход' },
    { value: 'MONTHS:3', label: '3 мес' },
    { value: 'MONTHS:6', label: '6 мес' },
];
const REALIZATION = 'REALIZATION';

const refOf = (w: Pick<WishlistItem, 'id' | 'kind'>): SandboxRef => ({ type: w.kind === 'WISHLIST' ? 'EVENT' : 'FUND', id: w.id });
const keyOf = (r: SandboxRef) => `${r.type}:${r.id}`;

function Circle({ on, disabled, label, onClick }: { on: boolean; disabled?: boolean; label: string; onClick?: () => void }) {
    return (
        <button type="button" role="checkbox" aria-checked={on} aria-label={label} disabled={disabled} onClick={onClick}
            className="flex size-11 shrink-0 items-center justify-center disabled:cursor-default disabled:opacity-40">
            <span className={cn('flex size-6 items-center justify-center rounded-full border-2',
                on ? 'border-sf-kind-hot bg-sf-kind-hot text-sf-on-accent' : 'border-sf-kind-hot bg-transparent text-transparent')}>
                <Check size={14} strokeWidth={3} aria-hidden="true" />
            </span>
        </button>
    );
}

function Row({ lead, name, sub, amount, onOpen, children }: {
    lead: React.ReactNode; name: string; sub: string; amount: number; onOpen?: () => void; children?: React.ReactNode;
}) {
    const body = (
        <>
            <span className="flex min-w-0 flex-1 flex-col text-left">
                <span className="truncate text-sf-body font-semibold">{name}</span>
                <span className="text-sf-label leading-[1.35] text-sf-muted">{sub}</span>
            </span>
            <span className="shrink-0 whitespace-nowrap text-sf-body tabular-nums">{fmtNum(amount)}<span className="text-[.6em]"> ₽</span></span>
            {onOpen && <ChevronRight size={16} className="shrink-0 text-sf-muted" aria-hidden="true" />}
        </>
    );
    return (
        <div className="flex flex-col border-b border-sf-rule py-1.5">
            <div className="flex items-center gap-1">
                {lead}
                {onOpen
                    ? <button type="button" onClick={onOpen} aria-label={`Решить «${name}»`} className="flex min-w-0 flex-1 items-center gap-2 py-1.5">{body}</button>
                    : <div className="flex min-w-0 flex-1 items-center gap-2 py-1.5">{body}</div>}
            </div>
            {children && <div className="pl-12">{children}</div>}
        </div>
    );
}

/** «Примерить сумму» (п. 11; П13): сумма и когда; строка «а если» не сохраняется, «Сохранить хотелкой» делает хотелку. */
function TryAmount({ tomorrow, adhoc, onAdd, onRemove, onSave }: {
    tomorrow: string;
    adhoc: SandboxTryOn[];
    onAdd: (amount: number, date: string) => void;
    onRemove: (i: number) => void;
    onSave: (i: number) => void;
}) {
    const [amount, setAmount] = useState('');
    const [date, setDate] = useState('');
    const sum = amountValue(amount);
    const can = sum != null && sum > 0 && date >= tomorrow;
    return (
        <div className="flex flex-col gap-1">
            <form onSubmit={e => { e.preventDefault(); if (can) { onAdd(sum!, date); setAmount(''); setDate(''); } }}
                className="flex flex-wrap items-center gap-2 rounded-[18px] border-[1.5px] border-dashed border-sf-bar-go px-3 py-2.5">
                <button type="submit" disabled={!can} className="flex items-center gap-2 text-sf-control disabled:cursor-default">
                    <Plus size={18} strokeWidth={1.8} aria-hidden="true" />Примерить сумму
                </button>
                <span className="ml-auto flex gap-1.5">
                    <AmountInput value={amount} onChange={setAmount} placeholder="сумма ₽" aria-label="Примерить сумму, ₽" hidePreview
                        className="h-10 w-24 rounded-sf-field border-0 bg-sf-chip px-2.5 text-sf-note" />
                    <input type="date" aria-label="Примерить сумму — когда" min={tomorrow} value={date} onChange={e => setDate(e.target.value)}
                        className="h-10 w-[8.5rem] rounded-sf-field bg-sf-chip px-2 text-sf-note outline-none" />
                </span>
            </form>
            {adhoc.map((t, i) => (
                <div key={`${t.amount}${t.date}${i}`} className="flex items-center gap-2 border-b border-sf-rule py-2">
                    <span className="flex size-6 shrink-0 items-center justify-center rounded-full bg-sf-muted text-sf-on-accent" aria-hidden="true">
                        <Check size={14} strokeWidth={3} />
                    </span>
                    <span className="flex min-w-0 flex-1 flex-col">
                        <span className="text-sf-body font-semibold">«а если» {fmtNum(t.amount)}</span>
                        <span className="text-sf-label text-sf-muted">{fmtDayShort(t.date)} · не сохраняется</span>
                    </span>
                    <Button variant="soft" size="s" onClick={() => onSave(i)}>Сохранить хотелкой</Button>
                    <IconButton aria-label="Убрать «а если»" onClick={() => onRemove(i)} className="text-sf-muted"><X size={16} /></IconButton>
                </div>
            ))}
        </div>
    );
}

export default function Wishlist() {
    const today = serverTodayIso(new Date());
    const tomorrow = addDays(today, 1);
    const [scope, setScope] = useState('NEXT');
    /** Чей черновик (ANO-152): пока /me не ответил, примерка не читается и не пишется. */
    const [owner, setOwner] = useState<string | null>(null);
    const [draft, setDraft] = useState<SandboxState>(emptyState);
    const [resp, setResp] = useState<SandboxResponse | null>(null);
    const [error, setError] = useState<string | null>(null);
    /** Заметка о сбросе примерки или о записи; гасится следующим действием. */
    const [notice, setNotice] = useState<string | null>(null);
    /** Хотелки со статусом и созданным — для «Решено», «Отложено» и вопросов (`/wishlist/simulation`). */
    const [wishes, setWishes] = useState<WishlistItem[] | null>(null);
    const [funds, setFunds] = useState<TargetFund[]>([]);
    const [version, setVersion] = useState(0);
    const changed = useCallback(() => setVersion(v => v + 1), []);
    const [hints, setHints] = useState<HintsSettings | null>(null);
    const [deciding, setDeciding] = useState<string | null>(null);
    const [day, setDay] = useState<string | null>(null);
    const [adding, setAdding] = useState(false);
    const [showDismissed, setShowDismissed] = useState(false);
    const [statusErrors, setStatusErrors] = useState<Record<string, string>>({});
    const [dismiss, setDismiss] = useState<{ item: WishlistItem; to: 'DISMISSED' | 'OPEN' } | null>(null);
    const [dismissBusy, setDismissBusy] = useState(false);
    const [dismissError, setDismissError] = useState<string | null>(null);
    const [remove, setRemove] = useState<WishlistItem | null>(null);
    const [removeBusy, setRemoveBusy] = useState(false);
    const [removeError, setRemoveError] = useState<string | null>(null);
    const [removeAsksMoney, setRemoveAsksMoney] = useState(false);

    useEffect(() => {
        fetchMe().then(me => { setOwner(me.id); setDraft(loadSandbox(me.id)); }).catch(() => setError(LOAD_FAILED));
        loadHints().then(setHints).catch(() => setHints(null));
    }, []);
    useEffect(() => { if (owner) saveSandbox(owner, draft); }, [owner, draft]);
    useEffect(() => {
        let cancelled = false;
        Promise.all([fetchWishlistSimulation(1), fetchFunds()])
            .then(([sim, f]) => { if (!cancelled) { setWishes(sim.items); setFunds(f.funds); } })
            .catch(() => { if (!cancelled) setError(LOAD_FAILED); });
        return () => { cancelled = true; };
    }, [version]);

    // «До покупки» (П3): срок — до самой поздней примеренной даты; те же подставленные даты, что уходят в запрос.
    const realization = useMemo(() => realizationScope([
        ...draft.enabled.map(t => (t.date ? requestTry(t, today).date : t.date)),
        ...draft.adhoc.map(t => t.date),
    ]), [draft, today]);
    useEffect(() => { if (scope === REALIZATION && realization == null) setScope('NEXT'); }, [scope, realization]);
    const effectiveScope = scope === REALIZATION ? realization ?? undefined : scope === 'NEXT' ? undefined : scope;

    const request = useMemo<SandboxRequest>(() => ({
        scope: effectiveScope,
        tryOn: [
            ...draft.enabled.filter(t => t.date).map(t => requestTry(t, today)),
            ...draft.adhoc.filter(t => t.date),
        ],
        exclude: [],
    }), [effectiveScope, draft, today]);

    // Примерка — через 200 мс после изменения; опоздавший ответ не применяется.
    const seq = useRef(0);
    useEffect(() => {
        if (!owner) return;
        const n = ++seq.current;
        const t = setTimeout(() => {
            postPocketSandbox(request)
                .then(r => {
                    if (n !== seq.current) return;
                    setResp(r);
                    setError(null);
                    setDraft(s => { const next = reconcile(s, r.items); return differs(s, next) ? next : s; });
                })
                .catch(() => {
                    if (n !== seq.current) return;
                    // 400 — протухшая ссылка в черновике (хотелку решили или удалили в другом месте): чистый ответ без
                    // примерки, черновик сверяется, заметка — до следующего действия (ANO-30).
                    postPocketSandbox({ scope: effectiveScope, tryOn: [], exclude: [] })
                        .then(clean => {
                            if (n !== seq.current) return;
                            setResp(clean);
                            setDraft(s => { const next = reconcile(s, clean.items); return differs(s, next) ? next : s; });
                            setNotice('Примерка сброшена — попробуйте ещё раз');
                            setError(null);
                        })
                        .catch(() => setError(LOAD_FAILED));
                });
        }, 200);
        return () => clearTimeout(t);
    }, [owner, request, effectiveScope, version]);

    const sandboxItems = resp?.items ?? [];
    const sandboxOf = (w: WishlistItem): SandboxItem | undefined => sandboxItems.find(s => sameRef(s.ref, refOf(w)));
    const paramsOf = (ref: SandboxRef): SandboxTryOn | null => draft.enabled.find(t => sameRef(t.ref, ref)) ?? null;
    const fundOf = (w: WishlistItem) => (w.convertedTo?.kind === 'FUND' ? funds.find(f => f.id === w.convertedTo!.id) ?? null : null);

    const toggle = (s: SandboxItem, on: boolean) => {
        setNotice(null);
        setDraft(d => ({ ...d, enabled: on ? [...d.enabled.filter(t => !sameRef(t.ref, s.ref)), defaultTryOn(s)] : d.enabled.filter(t => !sameRef(t.ref, s.ref)) }));
    };
    const setParams = (p: SandboxTryOn) => setDraft(d => ({ ...d, enabled: [...d.enabled.filter(t => !sameRef(t.ref, p.ref)), p] }));
    const afterWrite = (ref: SandboxRef) => { setDraft(s => forgetRef(s, ref)); changed(); };

    const changeStatus = (w: WishlistItem, status: WishlistStatus, deleteArtifact = false) =>
        (w.kind === 'WISHLIST' ? setEventWishlistStatus : setFundWishlistStatus)(w.id, status, deleteArtifact);

    /** «Отложить» и «Вернуть в обсуждение»: с созданным — сначала вопрос (ANO-210, ANO-226); отказ — строкой у хотелки. */
    const status = async (w: WishlistItem, to: 'DISMISSED' | 'OPEN') => {
        setNotice(null);
        if (dismissQuestion(w)) { setDismissError(null); setDismiss({ item: w, to }); return; }
        setStatusErrors(e => { const n = { ...e }; delete n[w.id]; return n; });
        const failure = await attempt(() => changeStatus(w, to));
        if (failure) { setStatusErrors(e => ({ ...e, [w.id]: failure })); return; }
        setDeciding(null);
        afterWrite(refOf(w));
        if (to === 'DISMISSED') setNotice(dismissedNotice(w.name));
    };
    const confirmDismiss = async (alsoArtifact: boolean) => {
        if (!dismiss?.item.convertedTo) return;
        const { item, to } = dismiss;
        setDismissBusy(true);
        setDismissError(null);
        const failure = await attempt(() => changeStatus(item, to, alsoArtifact), err => dismissFailure(err, item.convertedTo!.kind, to, fundOf(item)?.purchaseType));
        setDismissBusy(false);
        if (failure) { setDismissError(failure); return; }
        setDismiss(null);
        setDeciding(null);
        afterWrite(refOf(item));
        if (to === 'DISMISSED') setNotice(dismissedNotice(item.name));
    };
    const closeDismiss = () => { setDismiss(null); if (dismissError) changed(); };

    const openRemove = (w: WishlistItem) => { setRemoveError(null); setRemoveAsksMoney(false); setRemove(w); };
    /** @param money ответ «что с деньгами» (ANO-198); нет — первая попытка: копилка с деньгами ответит вопросом */
    const confirmRemove = async (alsoArtifact: boolean, money?: FundMoney) => {
        if (!remove) return;
        const w = remove;
        setRemoveBusy(true);
        setRemoveError(null);
        const part = (kind: Deletable, id: string) => ({ kind, run: () => (kind === 'EVENT' ? deleteEvent(id) : deleteFund(id, money)) });
        const parts = [part(w.kind === 'WISHLIST' ? 'EVENT' : 'FUND', w.id)];
        if (alsoArtifact && w.convertedTo) parts.push(part(w.convertedTo.kind, w.convertedTo.id));
        const failure = await deleteTogether(parts);
        setRemoveBusy(false);
        if (!money && asksWhereMoney(failure)) { setRemoveAsksMoney(true); return; }
        if (failure) { setRemoveError(failure); return; }
        setRemove(null);
        setDeciding(null);
        afterWrite(refOf(w));
    };
    const closeRemove = () => { setRemove(null); if (removeError || removeAsksMoney) changed(); };

    const addAdhoc = (amount: number, date: string) => { setNotice(null); setDraft(s => ({ ...s, adhoc: [...s.adhoc, { ref: null, amount, date }] })); };
    const removeAdhoc = (i: number) => { setNotice(null); setDraft(s => ({ ...s, adhoc: s.adhoc.filter((_, k) => k !== i) })); };
    const saveAdhoc = (i: number) => {
        const t = draft.adhoc[i];
        setNotice(null);
        createWishlistItem({ description: 'Из примерки', plannedAmount: t.amount, date: t.date })
            .then(() => { setDraft(s => ({ ...s, adhoc: s.adhoc.filter(x => !(x.amount === t.amount && x.date === t.date)) })); changed(); })
            .catch(e => setError(writeFailure(e)));
    };

    const changeHints = (next: HintsSettings) => { setHints(next); saveHints(next); };

    const rows = withoutMade(wishes ?? []);
    const open = rows.filter(w => w.status === 'OPEN');
    const fixed = rows.filter(w => w.status === 'FIXED');
    const dismissed = rows.filter(w => w.status === 'DISMISSED');
    const triedNames = [
        // Без даты в примерку не идёт (запрос выше) — и в шапке не называется.
        ...draft.enabled.filter(t => t.date).flatMap(t => { const s = sandboxItems.find(x => sameRef(x.ref, t.ref)); return s ? [s.name] : []; }),
        ...draft.adhoc.filter(t => t.date).map(t => `а если ${fmtNum(t.amount)}`),
    ];
    const decidingWish = deciding ? open.find(w => keyOf(refOf(w)) === deciding) : undefined;
    const decidingItem = decidingWish && sandboxOf(decidingWish);
    const noWishes = wishes != null && wishes.length === 0;
    const hint = firstTryOn(hints);

    const traj = resp?.fitted.trajectory ?? [];
    const end = resp?.fitted.horizon.endDate ?? '';
    const shown = traj.flatMap((p, i) => (p.date <= end ? [i] : []));
    const marks = resp ? resp.itemDeltas.flatMap(d => {
        const first = d.days[0]?.date;
        const name = d.ref ? sandboxItems.find(s => sameRef(s.ref, d.ref))?.name : 'а если';
        return first && name && first <= end ? [{ date: first, name }] : [];
    }) : [];
    const now = resp && pocketResult(resp.baseline);
    const tried = resp && pocketResult(resp.fitted);

    const answer = resp && now && tried && (
        <section className="flex flex-col gap-3 rounded-sf-plate bg-sf-plate px-3.5 py-3.5 lg:px-5 lg:py-[18px]">
            <Choices name="tryon-scope" label="До какого дня" look="chip"
                options={[...SCOPES, ...(realization ? [{ value: REALIZATION, label: 'До покупки' }] : [])]} value={scope}
                onChange={v => { setNotice(null); setScope(v); }} />
            <div className="flex items-end justify-between gap-3">
                <span className="flex flex-col">
                    <span className="text-sf-label text-sf-muted">{now.label} до {fmtDayShort(end)} — сейчас</span>
                    <Money value={fmtNum(now.amount)} size="s" className="text-sf-muted" />
                </span>
                {triedNames.length > 0 && (
                    <>
                        <span aria-hidden="true" className="pb-1 text-sf-muted">→</span>
                        <span className="flex flex-col items-end text-right">
                            <span className="text-sf-label text-sf-muted">{triedLabel(triedNames)}{tried.label !== now.label ? ` · ${tried.label.toLowerCase()}` : ''}</span>
                            <Money value={fmtNum(tried.amount)} size="m" />
                        </span>
                    </>
                )}
            </div>
            {triedNames.length > 0 && resp.fitted.pocket < 0 && (
                <p className="text-sf-label text-sf-kind-ozh">
                    не хватит {fmtNum(-resp.fitted.pocket)} — {fmtDayShort(resp.fitted.minPoint.date)}
                </p>
            )}
            <TryOnChart dates={shown.map(i => traj[i].date)} base={triedNames.length ? shown.map(i => Number(resp.baseline.trajectory[i]?.balance ?? 0)) : null}
                fit={shown.map(i => Number(traj[i].balance))} marks={marks} onDay={setDay} label="Остаток по дням со всем примеренным" />
            <p className="text-sf-label leading-[1.4] text-sf-muted">Нажми на день — что в нём. Ничего не сохраняется, пока не нажмёшь «В план».</p>
        </section>
    );

    return (
        <div className="px-sf-gutter pb-8 pt-3 font-sf text-sf-ink lg:grid lg:grid-cols-[minmax(0,1fr)_440px] lg:items-start lg:gap-x-10">
            <div className="flex flex-col gap-3">
                {error && <div className="rounded-sf-plate bg-sf-plate p-4 text-center text-sf-note">{error}</div>}
                {notice && !error && <div className="rounded-sf-plate bg-sf-plate px-4 py-2.5 text-sf-label text-sf-muted">{notice}</div>}
                {hint && hints && (
                    <div role="note" className="relative flex flex-col gap-2 rounded-[20px] bg-sf-accent-soft px-4 py-3.5">
                        <IconButton aria-label="Скрыть подсказку" onClick={() => changeHints(closeHint(hints, 'tryon'))} className="absolute right-1 top-1 text-sf-muted">
                            <X size={16} strokeWidth={1.8} />
                        </IconButton>
                        <span className="pr-9 text-sf-body font-semibold">{TRYON_HINT.title}</span>
                        <span className="text-sf-note leading-[1.45]">{TRYON_HINT.text}</span>
                        <button type="button" onClick={() => changeHints(hideAllHints(hints))} className="self-start text-sf-label text-sf-accent underline">
                            Скрыть все подсказки
                        </button>
                    </div>
                )}
                {answer}
                {!resp && !error && <div className="animate-pulse p-6 text-center text-sf-muted">Загрузка…</div>}
            </div>

            <div className="mt-3 flex flex-col gap-1 lg:mt-0">
                <TryAmount tomorrow={tomorrow} adhoc={draft.adhoc} onAdd={addAdhoc} onRemove={removeAdhoc} onSave={saveAdhoc} />

                {noWishes && draft.adhoc.length === 0 && (
                    <div className="mt-2 flex flex-col gap-1.5 rounded-[20px] border-[1.5px] border-dashed border-sf-bar-go px-4 py-3.5">
                        <span className="text-sf-label leading-[1.4] text-sf-muted">Как это выглядит</span>
                        <span className="text-sf-note leading-[1.45]"><b>Телефон</b>, 30 000 после зарплаты → свободно до 25 дек. станет 8 000 вместо 38 000.</span>
                        <span className="text-sf-note leading-[1.45]">Частями на 12 мес под 18 % — по 2 750 в месяц, переплата 3 005.</span>
                    </div>
                )}

                <h2 className="mt-3 px-1 text-sf-label font-semibold text-sf-muted">Хотелки</h2>
                {noWishes && <p className="px-1 text-sf-label leading-[1.4] text-sf-muted">Пока нет. Хотелка — покупка, о которой думаешь: её можно примерять, пока не решишь.</p>}
                {wishes != null && !noWishes && open.length === 0 && <p className="px-1 text-sf-label text-sf-muted">В обсуждении пусто.</p>}
                {open.map(w => {
                    const s = sandboxOf(w);
                    const p = s ? paramsOf(s.ref) : null;
                    const on = p != null;
                    return (
                        <Row key={w.id} name={w.name} amount={p?.amount ?? s?.amount ?? w.amount}
                            sub={s ? wishLine(s, p, today) : 'из неё уже создан план — вне примерки'}
                            lead={<Circle on={on} disabled={!s} label={on ? `Убрать «${w.name}» из примерки` : `Примерить «${w.name}»`}
                                onClick={() => s && toggle(s, !on)} />}
                            onOpen={s ? () => setDeciding(keyOf(s.ref)) : undefined}>
                            {!s && (
                                <span className="flex gap-4">
                                    <button type="button" onClick={() => status(w, 'DISMISSED')} className="text-sf-label text-sf-accent underline">Отложить</button>
                                    <button type="button" onClick={() => openRemove(w)} className="text-sf-label text-sf-accent underline">Удалить</button>
                                </span>
                            )}
                            {statusErrors[w.id] && <p className="text-sf-label text-sf-error">{statusErrors[w.id]}</p>}
                        </Row>
                    );
                })}

                {fixed.length > 0 && <h2 className="mt-4 px-1 text-sf-label font-semibold text-sf-muted">Решено</h2>}
                {fixed.map(w => {
                    const s = sandboxOf(w);
                    const extra = s && !s.inBaseline && w.kind === 'SAVINGS' && w.targetDate ? ' · не резервируется' : '';
                    return (
                        <Row key={w.id} name={w.name} amount={w.amount} sub={decidedLine(w, fundOf(w)) + extra}
                            lead={<Circle on disabled label={`«${w.name}» решено`} />}>
                            <span className="flex flex-wrap gap-x-4">
                                <button type="button" onClick={() => status(w, 'OPEN')} className="text-sf-label text-sf-accent underline">Вернуть в обсуждение</button>
                                <button type="button" onClick={() => status(w, 'DISMISSED')} className="text-sf-label text-sf-accent underline">Отложить</button>
                                <button type="button" onClick={() => openRemove(w)} className="text-sf-label text-sf-accent underline">Удалить</button>
                            </span>
                            {statusErrors[w.id] && <p className="text-sf-label text-sf-error">{statusErrors[w.id]}</p>}
                        </Row>
                    );
                })}

                {dismissed.length > 0 && (
                    <button type="button" aria-expanded={showDismissed} onClick={() => setShowDismissed(v => !v)}
                        className="mt-2 flex h-12 items-center justify-between border-b border-sf-rule px-1 text-sf-control">
                        <span>Отложено — {dismissed.length}</span>
                        <ChevronDown size={16} className={cn('text-sf-muted transition-transform', showDismissed && 'rotate-180')} aria-hidden="true" />
                    </button>
                )}
                {showDismissed && dismissed.map(w => (
                    <Row key={w.id} name={w.name} amount={w.amount} sub={w.targetDate ? fmtDayShort(w.targetDate) : 'срок не задан'}
                        lead={<IconButton aria-label={`Удалить «${w.name}»`} onClick={() => openRemove(w)} className="text-sf-muted"><Trash2 size={16} /></IconButton>}>
                        <button type="button" onClick={() => status(w, 'OPEN')} className="text-sf-label text-sf-accent underline">Вернуть в обсуждение</button>
                        {statusErrors[w.id] && <p className="text-sf-label text-sf-error">{statusErrors[w.id]}</p>}
                    </Row>
                ))}

                <button type="button" onClick={() => setAdding(true)}
                    className="mt-3 flex h-12 items-center justify-center gap-1.5 rounded-[18px] border-[1.5px] border-dashed border-sf-bar-go text-sf-control font-semibold text-sf-accent transition-colors hover:bg-sf-accent-soft">
                    <Plus size={16} strokeWidth={2} aria-hidden="true" />Новая хотелка
                </button>
            </div>

            {decidingWish && decidingItem && resp && (
                <DecideSheet item={decidingItem} tried={paramsOf(decidingItem.ref) != null} params={paramsOf(decidingItem.ref)}
                    page={resp} request={request} today={today} was={resp.baseline.pocket} onParams={setParams}
                    onFixed={() => { setDeciding(null); afterWrite(decidingItem.ref); }}
                    onDismiss={() => { setDeciding(null); status(decidingWish, 'DISMISSED'); }}
                    onDelete={() => { setDeciding(null); openRemove(decidingWish); }}
                    onClose={() => setDeciding(null)} />
            )}
            {day && resp && (
                <>
                    <DaySheet data={resp.fitted} date={day} size="narrow" onDate={setDay} onClose={() => setDay(null)} />
                    <DaySheet data={resp.fitted} date={day} size="wide" floating onDate={setDay} onClose={() => setDay(null)} />
                </>
            )}
            {adding && <NewWishSheet tomorrow={tomorrow} onCreated={changed} onClose={() => setAdding(false)} />}
            {dismiss && dismissQuestion(dismiss.item) && (
                <DismissWishlistDialog open item={dismiss.item} question={dismissQuestion(dismiss.item, fundOf(dismiss.item)?.purchaseType)!} to={dismiss.to}
                    busy={dismissBusy} error={dismissError} onClose={closeDismiss} onConfirm={confirmDismiss} />
            )}
            {remove && (
                <DeleteWishlistDialog open item={remove} busy={removeBusy} error={removeError} asksMoney={removeAsksMoney}
                    onClose={closeRemove} onConfirm={confirmRemove} />
            )}
        </div>
    );
}
