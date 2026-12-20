import { useEffect, useRef, useState, useCallback } from 'react';
import { cn } from '@/lib/utils';
import {
    fetchFunds, createFund, updateFund, deleteFund, transferToFund, fetchAccounts, fetchEvents, fetchPocket,
    previewContributions, scheduleContributions,
} from '../api';
import { confirmQuestion, needsConfirmation, transferFreeLine } from '../lib/transferConfirm';
import { asksWhereMoney, deleteTogether, writeFailure } from '../lib/writeFailure';
import FundMoneyQuestion from '../components/FundMoneyQuestion';
import {
    WHERE_MAIN_SUB, WHERE_OWN_SUB, WHERE_TITLE, accountChoices, fundAccountHint, onAccountWhere, ownAccountChoices,
    ON_MAIN_WHERE, type AccountChoice,
} from '../lib/fundAccount';
import { NZ_ON_ACCOUNT_NOTE, NZ_TITLE, nzOnCardNote, reserveOf } from '../lib/reserve';
import { NZ_MEANING } from '../lib/help';
import { fmtDayMonth, fmtNum, fmtRub } from '../lib/format';
import { todayIso } from '../lib/factDate';
import { closeHint, firstGoals, GOALS_HINT, hideAllHints, loadHints, saveHints } from '../lib/hints';
import NzSheet from '../components/pocket/NzSheet';
import AddCardSheet from '../components/money/AddCardSheet';
import QuickAddModal from '../components/Fab';
import FormSheet from '../components/FormSheet';
import { openUpdateBalances } from '../components/frame/AppFrame';
import { Button, Chip, Choices, Field, IconButton } from '@/ds';
import type { Account, FinancialEvent, FundMoney, FundsOverview, HintsSettings, TargetFund, PocketResponse } from '../types/api';
import { CreditCard, Pencil, PiggyBank, Plus, Repeat, Trash2, X } from 'lucide-react';
import { fundTarget } from '../lib/fundTarget';
import {
    canContribute, canWithdraw, contributionsOf, emptyHint, freeLine, goalOrder, onMain, outOfPlanNote, planLines, previewLine, termDate,
    type GoalContributions, type GoalPlan,
} from '../lib/fundPlan';
import { AttemptKeys } from '../lib/attemptKey';
import { amountValue } from "../components/ui/amount-input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '../components/ui/select';
import type { PurchaseType } from '../types/api';

/**
 * Выбор счёта, на котором физически лежат деньги цели (ANO-9 §3.3). Пусто — деньги на основной карте: свой баланс,
 * пополняется «Отложить». Выбран счёт — накопленное становится остатком счёта, а «Отложить» уводит деньги с основной на
 * этот счёт (срез 4, п. 6).
 *
 * <p>Показывается, только когда счетов больше одного: с единственным счётом выбирать нечего,
 * а лишнее поле в форме — плата за возможность, которой ещё нет.
 *
 * <p>Подсказка говорит, что станет с накопленным (ANO-164): у листа правки она знает, была ли цель
 * на счёте и лежат ли на ней деньги. Слова — `lib/fundAccount.ts`, те же, что на карточке.
 *
 * <p>Счёт, где лежит другая цель, виден, но недоступен (ANO-203): раньше сервер отвечал на него 409
 * по-английски. Какие счета годятся — `accountChoices`.
 */
function FundAccountPicker({ accounts, funds, selfId, value, onChange, wasLinked = false, holdsOwnMoney = false }: {
    accounts: Account[];
    /** Цели: по ним видно, какой счёт уже занят. */
    funds: TargetFund[];
    /** Своя цель в листе правки — свой счёт ей не занят. */
    selfId?: string;
    value: string;
    onChange: (v: string) => void;
    /** Цель была на счёте до правки. */
    wasLinked?: boolean;
    /** На цели лежат деньги. */
    holdsOwnMoney?: boolean;
}) {
    const choices = accountChoices(accounts, funds, selfId);
    // Один подходящий счёт — это основная карта: цель поверх неё означала бы «вся моя
    // наличность и есть эта цель», выбирать там нечего.
    if (choices.length <= 1) return null;
    return (
        <div className="flex flex-col gap-1.5">
            <span className="px-1 text-sf-label text-sf-muted">Деньги лежат на счёте</span>
            <Select value={value || 'NONE'} onValueChange={v => onChange(v === 'NONE' ? '' : v)}>
                <SelectTrigger>
                    <SelectValue />
                </SelectTrigger>
                <SelectContent>
                    <SelectItem value="NONE">Без своего счёта</SelectItem>
                    {choices.map(c => (
                        <SelectItem key={c.id} value={c.id} disabled={c.taken}>{c.label}</SelectItem>
                    ))}
                </SelectContent>
            </Select>
            {fundAccountHint({ linked: !!value, wasLinked, holdsOwnMoney }).map(line => (
                <span key={line} className="px-1 text-sf-label text-sf-muted">{line}</span>
            ))}
        </div>
    );
}

type FundPlace = 'account' | 'main';

/**
 * «Где будут лежать деньги» у новой цели (срез 4, п. 20; доска S4-G3). Свой счёт — советуем: в банке на карте будет столько
 * же, сколько в selfin; основная тоже работает — цена одной строкой. Счета — без основной (`ownAccountChoices`); занятый
 * другой целью виден, но недоступен; счёта нет — «Новый счёт» заводит накопительный здесь же.
 */
export function FundWhere({ where, onWhere, choices, accountId, onAccount, onAdd }: {
    where: FundPlace;
    onWhere: (w: FundPlace) => void;
    choices: AccountChoice[];
    accountId: string;
    onAccount: (id: string) => void;
    onAdd: () => void;
}) {
    const option = (value: FundPlace, title: string, sub: string, tag?: string) => (
        <label className={cn('flex gap-3 items-start rounded-2xl px-3.5 py-3 cursor-pointer',
            where === value && 'ring-2 ring-[var(--color-accent)]')}
            style={{ background: 'var(--color-surface)', border: '1px solid var(--color-border)' }}>
            <input type="radio" name="fund-where" className="mt-1 accent-[var(--color-accent)]"
                checked={where === value} onChange={() => onWhere(value)} />
            <span className="flex flex-col gap-0.5">
                <span className="text-[15px] font-semibold">
                    {title}{tag && <span className="font-normal text-muted-foreground"> — {tag}</span>}
                </span>
                <span className="text-xs text-muted-foreground">{sub}</span>
            </span>
        </label>
    );
    return (
        <div className="space-y-2">
            <p className="text-sm font-semibold">{WHERE_TITLE}</p>
            {option('account', 'На своём счёте', WHERE_OWN_SUB, 'советуем')}
            {where === 'account' && (
                <div className="flex flex-wrap gap-1.5">
                    <Choices name="fund-account" label="Счёт цели" look="chip" className="contents" value={accountId}
                        options={choices.filter(c => !c.taken).map(c => ({ value: c.id, label: c.label }))}
                        onChange={onAccount} />
                    {choices.filter(c => c.taken).map(c => <Chip key={c.id} disabled>{c.label}</Chip>)}
                    <Chip onClick={onAdd}><Plus size={14} strokeWidth={2} />Новый счёт</Chip>
                </div>
            )}
            {option('main', 'На основной карте', WHERE_MAIN_SUB)}
        </div>
    );
}

// ─── Общие куски листов ──────────────────────────────────────────────────────

function SheetHead({ title, sub }: { title: string; sub?: string | null }) {
    return (
        <div className="flex flex-col gap-1 px-1 pr-10">
            <span className="text-[20px] font-semibold leading-6">{title}</span>
            {sub && <span className="text-sf-label text-sf-muted">{sub}</span>}
        </div>
    );
}

const Label = ({ children }: { children: React.ReactNode }) => <span className="px-1 text-sf-label text-sf-muted">{children}</span>;

/**
 * «Ставить взносы в план» (срез 6, пп. 7–8; S6-G2): выключатель и строка взносов с бэка. Без срока или суммы выключатель
 * не нажимается, а строка говорит почему.
 */
function ContributionsToggle({ on, onChange, can, why, preview, standing = null, name }: {
    on: boolean;
    onChange: (v: boolean) => void;
    can: boolean;
    /** Почему нельзя: «Без срока взносы не посчитать». */
    why: string | null;
    preview: Preview;
    /** Взносы, что уже стоят и не меняются, — строкой карточки вместо пересчёта. */
    standing?: string | null;
    name: string;
}) {
    const active = on && can;
    return (
        <div className="flex flex-col gap-1.5 rounded-sf-plate bg-sf-accent-soft px-3.5 py-3">
            <label className={cn('flex items-center gap-2.5', can ? 'cursor-pointer' : 'cursor-default')}>
                <span className="flex-1 text-sf-body font-semibold">Ставить взносы в план</span>
                <input type="checkbox" role="switch" className="peer sr-only" checked={active} disabled={!can}
                    onChange={e => onChange(e.target.checked)} />
                <span aria-hidden="true"
                    className="relative h-[26px] w-11 shrink-0 rounded-full bg-sf-rule transition-colors after:absolute after:left-[3px] after:top-[3px] after:h-5 after:w-5 after:rounded-full after:bg-sf-page after:transition-transform peer-checked:bg-sf-accent peer-checked:after:translate-x-[18px] peer-focus-visible:ring-2 peer-focus-visible:ring-sf-accent peer-disabled:opacity-40" />
            </label>
            {!can && why && <span className="text-sf-note leading-[1.45]">{why}</span>}
            {active && (
                <>
                    <span className="text-sf-note leading-[1.45]">
                        {standing ?? previewText(preview)}
                    </span>
                    <span className="text-sf-label leading-[1.4] text-sf-muted">
                        {`В журнале — строкой «${name.trim() || 'цель'}» с «Оплачено», как любой платёж.`}
                    </span>
                </>
            )}
        </div>
    );
}

/** Почему выключатель взносов не нажимается: срок, потом сумма (п. 2). */
const whyNoContributions = (amount: number | null, date: string): string | null =>
    !date ? 'Без срока взносы не посчитать.' : amount == null || amount <= 0 ? 'Без суммы взносы не посчитать.' : null;

/** Строка взносов: посчитана, считается (`null`) или не посчиталась. */
type Preview = GoalContributions | null | 'failed';

const previewText = (p: Preview) =>
    p === 'failed' ? 'Не получилось посчитать взносы. Закрой лист и открой ещё раз.' : p ? previewLine(p) : 'Считаю взносы…';

/**
 * Строка взносов с бэка (п. 1): лист сам не считает. Ответ на прошлые сумму и срок не применяется — только последний.
 * `null` в запросе — строки нет.
 */
function usePreview(q: { amount: number; targetDate: string; accountId?: string | null; fundId?: string } | null): Preview {
    const [c, setC] = useState<Preview>(null);
    const seq = useRef(0);
    const key = q ? `${q.amount}|${q.targetDate}|${q.accountId ?? ''}|${q.fundId ?? ''}` : '';
    useEffect(() => {
        const n = ++seq.current;
        setC(null);
        if (!q) return;
        const t = setTimeout(() => {
            previewContributions(q)
                .then(r => { if (seq.current === n) setC(r); })
                .catch(() => { if (seq.current === n) setC('failed'); });
        }, 300);
        return () => clearTimeout(t);
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [key]);
    return c;
}

// ─── Новая цель ──────────────────────────────────────────────────────────────

type Term = '' | 'half' | 'year' | 'date' | 'none';

/**
 * Лист новой цели (срез 6, п. 7; доска S6-G2; на 1440 — окном). Срок чипами «полгода · год · к дате · без срока»,
 * «Ставить взносы в план» — включено, когда есть сумма и срок, строка взносов — с бэка; что станет со «Свободно»; «Где
 * будут лежать» — как в срезе 4. Тип «Кредит» ушёл: покупка в кредит — «Частями» в «Примерить покупку» (решение 78).
 */
export function CreateFundModal({ accounts, funds, onClose, onSuccess, onAccountAdded }: {
    accounts: Account[];
    funds: TargetFund[];
    onClose: () => void;
    onSuccess: () => void;
    /** «Новый счёт» в «Где будут лежать деньги» завёл накопительный — он нужен и в списке страницы. */
    onAccountAdded: (a: Account) => void;
}) {
    const [today] = useState(() => todayIso(new Date()));
    const [name, setName] = useState('');
    const [target, setTarget] = useState('');
    const [term, setTerm] = useState<Term>('');
    const [date, setDate] = useState('');
    const [contrib, setContrib] = useState(true);
    const choices = ownAccountChoices(accounts, funds);
    const [where, setWhere] = useState<FundPlace>('account');
    const [accountId, setAccountId] = useState(() => choices.find(c => !c.taken)?.id ?? '');
    const [adding, setAdding] = useState(false);
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState<string | null>(null);
    /** Концы «Свободно до …» и «2-й доход» — для строки о «Свободно». */
    const [ends, setEnds] = useState<{ next: string | null; second: string | null }>({ next: null, second: null });
    useEffect(() => {
        fetchPocket().then(p => setEnds(e => ({ ...e, next: p.horizon.endDate }))).catch(() => {});
        fetchPocket('SECOND_INCOME').then(p => setEnds(e => ({ ...e, second: p.horizon.endDate }))).catch(() => {});
    }, []);

    const amount = amountValue(target);
    const targetDate = term === 'half' ? termDate(today, 6) : term === 'year' ? termDate(today, 12) : term === 'date' ? date : '';
    const why = whyNoContributions(amount, targetDate);
    const contributions = contrib && why == null;
    const placeId = where === 'account' ? accountId || null : null;
    const preview = usePreview(contributions ? { amount: amount!, targetDate, accountId: placeId } : null);
    const free = contributions && preview && preview !== 'failed' && ends.next ? freeLine(preview, ends.next, ends.second) : null;

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!name.trim()) return;
        setLoading(true);
        setError(null);
        try {
            await createFund({
                name: name.trim(),
                targetAmount: amount ?? undefined,   // ANO-33
                targetDate: targetDate || undefined,
                purchaseType: 'SAVINGS',
                accountId: placeId,
                contributions,
            });
            onSuccess();
            onClose();
        } catch (err) {
            // ANO-203: текст сервера — по-английски; экран говорит, что знает наверняка.
            setError(writeFailure(err));
        } finally { setLoading(false); }
    };

    // Лист добавления встаёт вместо листа цели: два окна разом не открываются, поля цели остаются.
    if (adding) {
        return (
            <AddCardSheet purpose="SAVINGS" categories={[]} onClose={() => setAdding(false)}
                onAdded={(a) => { setAdding(false); onAccountAdded(a); setAccountId(a.id); }} />
        );
    }
    return (
        <FormSheet label="Новая цель" onClose={onClose}>
            <form onSubmit={handleSubmit} className="flex flex-col gap-3">
                <SheetHead title="Новая цель" />
                <div className="flex flex-col gap-1.5">
                    <Label>Название</Label>
                    <Field autoFocus aria-label="Название" placeholder="Отпуск" value={name} onChange={e => setName(e.target.value)} />
                </div>
                <div className="flex flex-col gap-1.5">
                    <Label>Сколько нужно</Label>
                    <Field look="amount" aria-label="Сколько нужно" inputMode="decimal" autoComplete="off" placeholder="0" suffix="₽"
                        value={target} onChange={e => setTarget(e.target.value)} invalid={target.trim() !== '' && amount == null} />
                </div>
                <div className="flex flex-col gap-1.5">
                    <Label>К какому сроку</Label>
                    <Choices name="goal-term" label="К какому сроку" look="chip" value={term} onChange={v => setTerm(v as Term)}
                        options={[
                            { value: 'half', label: 'полгода' },
                            { value: 'year', label: 'год' },
                            { value: 'date', label: term === 'date' && date ? `к ${fmtDayMonth(date)}` : 'к дате' },
                            { value: 'none', label: 'без срока' },
                        ]} />
                    {term === 'date' && (
                        <Field type="date" aria-label="Дата" min={today} value={date} onChange={e => setDate(e.target.value)} />
                    )}
                </div>
                <ContributionsToggle on={contrib} onChange={setContrib} can={why == null} why={term === '' && amount == null ? null : why}
                    preview={preview} name={name} />
                <FundWhere where={where} onWhere={setWhere} choices={choices} accountId={accountId}
                    onAccount={setAccountId} onAdd={() => setAdding(true)} />
                {free && <span role="status" className="px-1 text-sf-note leading-[1.4]">{free}</span>}
                <span className="px-1 text-sf-label leading-[1.4] text-sf-muted">Покупка в кредит — в «Примерить покупку».</span>
                {error && <p className="px-1 text-sf-note text-sf-error">{error}</p>}
                <Button type="submit" disabled={loading || !name.trim() || (where === 'account' && !accountId)}>
                    {loading ? 'Создаём…' : 'Создать цель'}
                </Button>
            </form>
        </FormSheet>
    );
}

// ─── «Отложить» в цель без своего счёта ──────────────────────────────────────

/**
 * ANO-88, решение владельца 26.09 (вариант А): то же число и то же слово, что в шапке, — «свободно». Отказ «больше, чем
 * свободно» переспрашивает словами сервера (Ц16).
 */
function TransferModal({ fund, pocket, onClose, onSuccess }: {
    fund: TargetFund;
    /** «Свободно» страницы: строка «сколько отложить» и «сегодня» для вопроса; null, пока его нет. */
    pocket: PocketResponse | null;
    onClose: () => void;
    onSuccess: () => void;
}) {
    const [amount, setAmount] = useState('');
    const [loading, setLoading] = useState(false);
    /** Отказ перевода словами экрана; лист остаётся открытым, сумма — на месте (ANO-205). */
    const [failure, setFailure] = useState<string | null>(null);
    // ANO-192, ревью #104: попытка живёт, пока лист открыт — повтор после сбоя тот же.
    const [attempts] = useState(() => new AttemptKeys());
    const freeLine = transferFreeLine(pocket);

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        const num = amountValue(amount);   // ANO-33: сумма может быть выражением
        // ANO-157: по «Свободно» больше не отказываем. Достаточно ли денег — знает
        // бэкенд, у которого есть и якоря, и факты; здесь остаётся только «сумма введена».
        if (!num || num <= 0) return;
        setLoading(true);
        setFailure(null);
        try {
            try {
                await transferToFund(attempts, fund.id, num);
            } catch (err) {
                // Подтверждаемый отказ — единственный, который мы предлагаем отменить.
                // Безусловный («снять больше накопленного») пробрасываем: повтор с confirm
                // упёрся бы в тот же отказ, а вопрос был бы враньём.
                if (!needsConfirmation(err)) throw err;
                if (!confirm(confirmQuestion(err, pocket))) return;
                await transferToFund(attempts, fund.id, num, true);
            }
            onSuccess();
            onClose();
        } catch (err) {
            // ANO-205: раньше лист молчал — кнопка снова активна, и ни слова, записалось ли.
            setFailure(writeFailure(err));
        } finally { setLoading(false); }
    };

    return (
        <FormSheet label={`Отложить в «${fund.name}»`} onClose={onClose}>
            <form onSubmit={handleSubmit} className="flex flex-col gap-3">
                <SheetHead title="Отложить" sub={`${fund.name}${freeLine ? ` · ${freeLine}` : ''}`} />
                <Field look="amount" autoFocus aria-label="Сумма" inputMode="decimal" autoComplete="off" placeholder="0" suffix="₽"
                    value={amount} onChange={e => setAmount(e.target.value)} />
                {failure && <p className="px-1 text-sf-note text-sf-error">{failure}</p>}
                <Button type="submit" disabled={loading || !amountValue(amount)}>
                    {loading ? 'Откладываем…' : 'Отложить'}
                </Button>
            </form>
        </FormSheet>
    );
}

// ─── «Снять» ─────────────────────────────────────────────────────────────────

/**
 * «Снять» из цели (хвост спринта 9, 5.1): отрицательный перевод, тот же `POST /funds/{id}/transfer` (ANO-87). Больше
 * накопленного не снять — это арифметика, а не запрет, поэтому кнопка ждёт, а строка говорит, сколько есть. Сегодняшним
 * днём: прошлым бэк снятие не пишет.
 */
export function WithdrawSheet({ fund, onClose, onSuccess }: { fund: TargetFund; onClose: () => void; onSuccess: () => void }) {
    const [amount, setAmount] = useState('');
    const [loading, setLoading] = useState(false);
    const [failure, setFailure] = useState<string | null>(null);
    const [attempts] = useState(() => new AttemptKeys());
    const holds = Number(fund.currentBalance);
    const num = amountValue(amount);
    const over = num != null && num > holds;

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!num || num <= 0 || over) return;
        setLoading(true);
        setFailure(null);
        try {
            await transferToFund(attempts, fund.id, -num);
            onSuccess();
            onClose();
        } catch (err) {
            setFailure(writeFailure(err));
        } finally { setLoading(false); }
    };

    return (
        <FormSheet label={`Снять из «${fund.name}»`} onClose={onClose}>
            <form onSubmit={handleSubmit} className="flex flex-col gap-3">
                <SheetHead title="Снять" sub={`${fund.name} · отложено ${fmtRub(holds)}`} />
                <Field look="amount" autoFocus aria-label="Сумма" inputMode="decimal" autoComplete="off" placeholder="0" suffix="₽"
                    value={amount} onChange={e => setAmount(e.target.value)} invalid={over} />
                <span className="px-1 text-sf-label leading-[1.4] text-sf-muted">
                    {over ? `Отложено только ${fmtRub(holds)}.` : fund.accountId ? 'Деньги вернутся на основную карту.' : 'Деньги снова станут свободными.'}
                </span>
                {failure && <p className="px-1 text-sf-note text-sf-error">{failure}</p>}
                <Button type="submit" disabled={loading || !num || num <= 0 || over}>
                    {loading ? 'Снимаем…' : 'Снять'}
                </Button>
            </form>
        </FormSheet>
    );
}

// ─── «Поставить взносы» ──────────────────────────────────────────────────────

/** «Поставить взносы» у цели без них (срез 6, п. 2; Т5): строка с бэка по нынешнему остатку и сроку, одно нажатие. */
export function ContributeSheet({ fund, onClose, onSuccess }: { fund: TargetFund; onClose: () => void; onSuccess: () => void }) {
    const preview = usePreview({ amount: Number(fund.targetAmount), targetDate: fund.targetDate!, fundId: fund.id });
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const put = async () => {
        setBusy(true);
        setError(null);
        try {
            await scheduleContributions(fund.id);
            onSuccess();
            onClose();
        } catch (err) {
            setError(writeFailure(err));
        } finally { setBusy(false); }
    };
    return (
        <FormSheet label="Поставить взносы" onClose={onClose}>
            <SheetHead title="Поставить взносы" sub={`${fund.name} · ${fmtNum(fund.currentBalance)} из ${fmtNum(Number(fund.targetAmount))} ₽ до ${fmtDayMonth(fund.targetDate!)}`} />
            <div className="flex flex-col gap-1.5 rounded-sf-plate bg-sf-accent-soft px-3.5 py-3">
                <span className="text-sf-note leading-[1.45]">{previewText(preview)}</span>
                <span className="text-sf-label leading-[1.4] text-sf-muted">{`В журнале — строкой «${fund.name}» с «Оплачено», как любой платёж.`}</span>
            </div>
            {error && <p className="px-1 text-sf-note text-sf-error">{error}</p>}
            <Button disabled={busy || !preview || preview === 'failed' || preview.count === 0} onClick={put}>{busy ? 'Ставим…' : 'Поставить взносы'}</Button>
        </FormSheet>
    );
}

// ─── Правка цели ─────────────────────────────────────────────────────────────

/**
 * Лист правки (срез 6, п. 8; Ц19, Ц20): как был и «Ставить взносы в план». Сменили сумму или срок — взносы вперёд
 * пересчитывает бэк; выключили — снимает. Тип и ставка — только у кредитов, заведённых раньше (решение 78).
 */
export function EditFundModal({ fund, plan, startContributions = false, accounts, funds, onClose, onSuccess }: {
    fund: TargetFund;
    /** Взносы, что стоят у цели; null — нет; undefined — журнал не прочитан, выключателя нет: не врать «взносов нет». */
    plan: GoalPlan | null | undefined;
    /** Открыт «Поставить взносы» у цели без срока: выключатель включён, сохранение со сроком их поставит. */
    startContributions?: boolean;
    accounts: Account[];
    funds: TargetFund[];
    onClose: () => void;
    onSuccess: () => void;
}) {
    const credit = fund.purchaseType === 'CREDIT';
    const [name, setName] = useState(fund.name);
    const [target, setTarget] = useState(fund.targetAmount != null ? String(fund.targetAmount) : '');
    const [targetDate, setTargetDate] = useState(fund.targetDate ?? '');
    const [purchaseType, setPurchaseType] = useState<PurchaseType>(fund.purchaseType ?? 'SAVINGS');
    const [creditRate, setCreditRate] = useState(fund.creditRate != null ? String(fund.creditRate) : '');
    const [creditTermMonths, setCreditTermMonths] = useState(fund.creditTermMonths != null ? String(fund.creditTermMonths) : '');
    const [accountId, setAccountId] = useState(fund.accountId ?? '');
    const [contrib, setContrib] = useState(plan != null || startContributions);
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState<string | null>(null);
    /** Сервер отказал удалить цель с деньгами — спрашиваем, что с ними (ANO-198). */
    const [asksMoney, setAsksMoney] = useState(false);
    const [deleteError, setDeleteError] = useState<string | null>(null);

    const amount = amountValue(target);
    /** Взносы — у цели в плане: не кредит, не «Примерить покупку» в обсуждении. */
    const plannable = purchaseType !== 'CREDIT' && !outOfPlanNote(fund) && plan !== undefined;
    // На основной карте бэк взносов не ставит (`canSchedule`) — выключатель не обещает того, чего не будет.
    const why = onMain(accountId, accounts.find(a => a.isDefault)?.id ?? null)
        ? 'На основной карте взносы не ставятся: перевод с карты на неё же ничего не отложит.'
        : whyNoContributions(amount, targetDate);
    const contributions = plannable && contrib && why == null;
    // Взносы считаются из суммы, срока и счёта (`goalChangedIn` бэка).
    const accountChanged = accountId !== (fund.accountId ?? '');
    // Ничего из этого не трогали, взносы стоят — бэк их не пересчитает (п. 8): строка — как на карточке, а не пересчёт по
    // нынешнему остатку, который разошёлся бы с ней (стенд 05.12).
    const accent = plan && contributions && amount === fund.targetAmount && targetDate === (fund.targetDate ?? '') && !accountChanged
        ? planLines(fund, plan).accent : null;
    const standing = accent ? `${accent.charAt(0).toUpperCase()}${accent.slice(1)}.` : null;
    // Сменили счёт — накопленное считается по новому: предпросмотр с ним, а не с целью (у неё счёт прежний).
    const preview = usePreview(contributions && !standing
        ? accountChanged ? { amount: amount!, targetDate, accountId: accountId || null } : { amount: amount!, targetDate, fundId: fund.id }
        : null);

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!name.trim()) return;
        setLoading(true);
        setError(null);
        try {
            await updateFund(fund.id, {
                name: name.trim(),
                targetAmount: amount ?? undefined,   // ANO-33
                targetDate: targetDate || undefined,
                purchaseType,
                creditRate: purchaseType === 'CREDIT' && creditRate ? Number(creditRate) : undefined,
                creditTermMonths: purchaseType === 'CREDIT' && creditTermMonths ? Number(creditTermMonths) : undefined,
                accountId: accountId || null,
                // Не трогали — null: бэк сам пересчитает взносы вперёд, если сменились сумма или срок (п. 8).
                contributions: contributions !== (plan != null) ? contributions : null,
            });
            onSuccess();
            onClose();
        } catch (err) {
            // ANO-203: текст сервера — по-английски; экран говорит, что знает наверняка.
            setError(writeFailure(err));
        } finally { setLoading(false); }
    };

    /**
     * ANO-198. Первая попытка — без ответа про деньги: у цели со счётом своих денег нет, у пустой
     * спрашивать не о чем, и решает это сервер. Цель с деньгами отвечает 409 — тогда вопрос, а
     * ответ повторяет удаление с ним. Раньше отказ не ловился вовсе: лист молчал.
     *
     * @param money ответ на вопрос «что с деньгами»; нет — первая попытка
     */
    const handleDelete = async (money?: FundMoney) => {
        if (!money && !confirm(`Удалить цель «${fund.name}»? Это действие нельзя отменить.`)) return;
        setLoading(true);
        setDeleteError(null);
        const failure = await deleteTogether([{ kind: 'FUND', run: () => deleteFund(fund.id, money) }]);
        setLoading(false);
        if (!money && asksWhereMoney(failure)) {
            setAsksMoney(true);
            return;
        }
        if (failure) {
            setDeleteError(failure);
            return;
        }
        onSuccess();
        onClose();
    };

    return (
        <FormSheet label="Изменить цель" onClose={onClose}>
            <form onSubmit={handleSubmit} className="flex flex-col gap-3">
                <SheetHead title="Изменить цель" />
                <div className="flex flex-col gap-1.5">
                    <Label>Название</Label>
                    <Field autoFocus aria-label="Название" value={name} onChange={e => setName(e.target.value)} />
                </div>
                <div className="flex flex-col gap-1.5">
                    <Label>Сколько нужно</Label>
                    <Field look="amount" aria-label="Сколько нужно" inputMode="decimal" autoComplete="off" placeholder="0" suffix="₽"
                        value={target} onChange={e => setTarget(e.target.value)} invalid={target.trim() !== '' && amount == null} />
                </div>
                <div className="flex flex-col gap-1.5">
                    <Label>К какому сроку</Label>
                    <Field type="date" aria-label="К какому сроку" value={targetDate} onChange={e => setTargetDate(e.target.value)} />
                </div>
                {credit && (
                    <>
                        <div className="flex flex-col gap-1.5">
                            <Label>Тип покупки</Label>
                            <Select value={purchaseType} onValueChange={v => setPurchaseType(v as PurchaseType)}>
                                <SelectTrigger>
                                    <SelectValue />
                                </SelectTrigger>
                                <SelectContent>
                                    <SelectItem value="SAVINGS">Накопление</SelectItem>
                                    <SelectItem value="CREDIT">Кредит</SelectItem>
                                </SelectContent>
                            </Select>
                        </div>
                        {purchaseType === 'CREDIT' && (
                            <>
                                <Field type="number" min="0" max="99.99" step="0.01" aria-label="Процентная ставка"
                                    placeholder="Процентная ставка, % (необязательно)" value={creditRate}
                                    onChange={e => setCreditRate(e.target.value)} />
                                <Field type="number" min="1" max="360" step="1" aria-label="Срок кредита"
                                    placeholder="Срок кредита, мес. (необязательно)" value={creditTermMonths}
                                    onChange={e => setCreditTermMonths(e.target.value)} />
                            </>
                        )}
                    </>
                )}
                {plannable && (
                    <ContributionsToggle on={contrib} onChange={setContrib} can={why == null} why={why} preview={preview} standing={standing} name={name} />
                )}
                <FundAccountPicker accounts={accounts} funds={funds} selfId={fund.id} value={accountId} onChange={setAccountId}
                    wasLinked={fund.accountId != null} holdsOwnMoney={fund.currentBalance !== 0} />
                {error && <p className="px-1 text-sf-note text-sf-error">{error}</p>}
                <Button type="submit" disabled={loading || !name.trim()}>
                    {loading ? 'Сохраняем…' : 'Сохранить'}
                </Button>
            </form>
            {asksMoney ? (
                <FundMoneyQuestion
                    busy={loading}
                    onAnswer={money => handleDelete(money)}
                    onKeep={() => setAsksMoney(false)} />
            ) : (
                <Button variant="text" size="s" className="self-center text-sf-error hover:text-sf-error" onClick={() => handleDelete()} disabled={loading}>
                    <Trash2 size={15} /> Удалить цель
                </Button>
            )}
            {deleteError && <p className="px-1 text-sf-note text-sf-error">{deleteError}</p>}
        </FormSheet>
    );
}

// ─── Карточки ────────────────────────────────────────────────────────────────

/** Сумма карточки: 20, тонким, «₽» на 60 % (S6-G1). */
function Sum({ value }: { value: number }) {
    return (
        <span className="whitespace-nowrap text-[20px] font-light tracking-[-.02em] tabular-nums">
            {fmtNum(value)}<span className="text-[.6em] tracking-normal">{' ₽'}</span>
        </span>
    );
}

/** Где лежат деньги — строкой с значком счёта или карты (Ц13). */
function Where({ onAccount, text }: { onAccount: boolean; text: string }) {
    const Icon = onAccount ? PiggyBank : CreditCard;
    return (
        <span className="flex items-center gap-1.5 text-sf-label leading-[1.4] text-sf-muted">
            <Icon size={13} strokeWidth={1.8} aria-hidden="true" className="shrink-0" />{text}
        </span>
    );
}

const EditPencil = ({ label, onClick }: { label: string; onClick: () => void }) => (
    <IconButton aria-label={label} onClick={onClick} className="-my-3 -mr-3 text-sf-muted">
        <Pencil size={16} strokeWidth={1.7} />
    </IconButton>
);

const NZ_BG = 'bg-[linear-gradient(180deg,color-mix(in_srgb,var(--sf-accent-soft)_55%,var(--sf-page))_0%,color-mix(in_srgb,var(--sf-plate)_55%,var(--sf-page))_100%)]';

/**
 * НЗ — первой в «Целях» (срез 4, п. 19; срез 6: S6-G1, S6-G3). На основной карте — «сколько держать», «Изменить» и мягкое
 * «Перенести на свой счёт»; ноль — что это и «Задать НЗ»; на своём счёте — остаток счёта, «Отложить» и «Обновить
 * остаток», а карандаш открывает тот же лист НЗ. Не удаляется — правка только листом НЗ.
 */
export function ReserveCard({ nz, account, onSheet, onSave, onWithdraw }: {
    nz: TargetFund;
    account: Account | undefined;
    /** Лист НЗ; true — открыть сразу с «На своём счёте». */
    onSheet: (toAccount: boolean) => void;
    onSave: (f: TargetFund) => void;
    /** «Снять» — лист суммы; у НЗ только на своём счёте: на основной это уровень, а не деньги. */
    onWithdraw: (f: TargetFund) => void;
}) {
    const onCard = nz.accountId == null;
    const sum = onCard ? Number(nz.targetAmount ?? 0) : Number(nz.currentBalance);
    return (
        <div className={cn('mt-3 flex flex-col gap-2 rounded-[20px] px-4 py-3.5', NZ_BG)}>
            <div className="flex items-baseline justify-between gap-2.5">
                <span className="flex items-center gap-0.5">
                    <span className="text-sf-body font-semibold">{NZ_TITLE}</span>
                    {!onCard && <EditPencil label="Изменить НЗ" onClick={() => onSheet(false)} />}
                </span>
                <Sum value={sum} />
            </div>
            {onCard && sum === 0 ? (
                <>
                    <span className="text-sf-note leading-[1.45]">{NZ_MEANING}</span>
                    <div className="flex flex-wrap gap-2"><Button variant="soft" size="s" onClick={() => onSheet(false)}>Задать НЗ</Button></div>
                </>
            ) : (
                <>
                    <Where onAccount={!onCard} text={onCard ? ON_MAIN_WHERE : onAccountWhere(account)} />
                    <span className="text-sf-note leading-[1.45]">{onCard ? nzOnCardNote(sum) : NZ_ON_ACCOUNT_NOTE}</span>
                    <div className="flex flex-wrap gap-2">
                        {onCard ? (
                            <>
                                <Button variant="soft" size="s" onClick={() => onSheet(false)}>Изменить</Button>
                                <Button variant="soft" size="s" onClick={() => onSheet(true)}>Перенести на свой счёт</Button>
                            </>
                        ) : (
                            <>
                                <Button variant="soft" size="s" onClick={() => onSave(nz)}>Отложить</Button>
                                {canWithdraw(nz, null) && <Button variant="soft" size="s" onClick={() => onWithdraw(nz)}>Снять</Button>}
                                <Button variant="soft" size="s" onClick={openUpdateBalances}>Обновить остаток</Button>
                            </>
                        )}
                    </div>
                </>
            )}
        </div>
    );
}

/**
 * Карточка цели (срез 6, п. 6; Ц11–Ц18; S6-G1): «16 000 ₽ из 64 000», полоса; взносы акцентом или «взносов в плане нет ·
 * в нынешнем темпе — к …»; где лежат; «Отложить», «Обновить остаток», «Поставить взносы». Цель вне плана — бледнее, в конце.
 *
 * @param plan взносы цели; null — нет; undefined — журнал ещё не прочитан, о взносах карточка молчит
 */
export function FundCard({ fund, account, plan, mainId, onTransfer, onSave, onEdit, onContribute, onWithdraw }: {
    fund: TargetFund;
    /** Счёт, если цель лежит на нём; нет — деньги на основной карте (ANO-9 §3.3). */
    account: Account | undefined;
    plan: GoalPlan | null | undefined;
    /** Основная карта: цели на ней взносы не ставятся. */
    mainId: string | null;
    /** «Отложить» в цель без своего счёта — лист суммы. */
    onTransfer: (f: TargetFund) => void;
    /** «Отложить» в цель на своём счёте — форма «+» с этой целью (S4-G4). */
    onSave: (f: TargetFund) => void;
    onEdit: (f: TargetFund) => void;
    onContribute: (f: TargetFund) => void;
    /** «Снять» — лист суммы. */
    onWithdraw: (f: TargetFund) => void;
}) {
    // ANO-199: сумма цели необязательна — без неё полосы нет, на карточке одна сумма.
    const { pct } = fundTarget(fund);
    const reached = fund.status === 'REACHED';
    const lines = plan === undefined ? null : planLines(fund, plan);
    return (
        <div className={cn('mt-3 flex flex-col gap-2 rounded-[20px] bg-sf-plate px-4 py-3.5', outOfPlanNote(fund) && 'opacity-[.72]')}>
            <div className="flex items-baseline justify-between gap-2.5">
                <span className="flex min-w-0 items-center gap-0.5">
                    <span className="truncate text-sf-body font-semibold">{fund.name}</span>
                    <EditPencil label="Изменить цель" onClick={() => onEdit(fund)} />
                </span>
                <span className="whitespace-nowrap">
                    <Sum value={fund.currentBalance} />
                    {pct != null && <span className="text-sf-label text-sf-muted">{` из ${fmtNum(Number(fund.targetAmount))}`}</span>}
                </span>
            </div>
            {pct != null && (
                <span aria-hidden="true" className="flex h-1.5 overflow-hidden rounded-[3px] bg-sf-rule">
                    <span className="bg-sf-accent" style={{ width: `${pct}%` }} />
                </span>
            )}
            {lines?.accent && (
                <span className="flex items-center gap-1.5 text-sf-note font-medium leading-[1.4] text-sf-accent">
                    <Repeat size={13} strokeWidth={1.8} aria-hidden="true" className="shrink-0" />{lines.accent}
                </span>
            )}
            {lines?.note && <span className="text-sf-label leading-[1.4] text-sf-muted">{lines.note}</span>}
            <Where onAccount={!!fund.accountId} text={fund.accountId ? onAccountWhere(account) : ON_MAIN_WHERE} />
            {/* «Отложить»: на своём счёте — форма «+» с целью, без счёта — лист суммы (Ц16, Ц17). По «Свободно» кнопку НЕ
                прячем (ANO-157): ноль означает и «денег нет», и «мы про них ничего не знаем», а различает это только бэк. */}
            <div className="flex flex-wrap gap-2">
                {!reached && (
                    <Button size="s" onClick={() => (fund.accountId ? onSave(fund) : onTransfer(fund))}>Отложить</Button>
                )}
                {canWithdraw(fund, mainId) && <Button variant="soft" size="s" onClick={() => onWithdraw(fund)}>Снять</Button>}
                {fund.accountId && <Button variant="soft" size="s" onClick={openUpdateBalances}>Обновить остаток</Button>}
                {plan !== undefined && canContribute(fund, plan, mainId) && (
                    <Button variant="soft" size="s" onClick={() => onContribute(fund)}>Поставить взносы</Button>
                )}
            </div>
        </div>
    );
}

/** «Новая цель» под списком (Ц7): пунктиром, во всю ширину колонки. */
function NewGoal({ onClick }: { onClick: () => void }) {
    return (
        <button type="button" onClick={onClick}
            className="mt-3 flex h-12 items-center justify-center gap-1.5 rounded-[18px] border-[1.5px] border-dashed border-sf-bar-go text-sf-control font-semibold text-sf-accent transition-colors hover:bg-sf-accent-soft lg:max-w-[560px]">
            <Plus size={16} strokeWidth={2} aria-hidden="true" />Новая цель
        </button>
    );
}

/** Подсказка «После плана до … остаётся …» у того, у кого целей нет (п. 9; S6-G3). */
export function GoalsHint({ text, onCreate, onClose, onHideAll }: { text: string; onCreate: () => void; onClose: () => void; onHideAll: () => void }) {
    return (
        <div role="note" className="relative mt-3 flex flex-col gap-2 rounded-[20px] bg-sf-accent-soft px-4 py-3.5">
            <IconButton aria-label="Скрыть подсказку" onClick={onClose} className="absolute right-1 top-1 text-sf-muted">
                <X size={16} strokeWidth={1.8} />
            </IconButton>
            <span className="pr-9 text-sf-body font-semibold">{text}</span>
            <span className="text-sf-note leading-[1.45]">{GOALS_HINT}</span>
            <div className="flex flex-wrap items-center gap-2">
                <Button size="s" onClick={onCreate}>Завести цель</Button>
                <Button variant="text" size="s" className="text-sf-muted" onClick={onClose}>Не сейчас</Button>
            </div>
            <button type="button" onClick={onHideAll} className="self-start text-sf-label text-sf-accent underline">Скрыть все подсказки</button>
        </div>
    );
}

/** Пример с числами у того, у кого целей нет (S6-G3). */
export function GoalsExample() {
    return (
        <div className="mt-3 flex flex-col gap-1.5 rounded-[20px] border-[1.5px] border-dashed border-sf-bar-go px-4 py-3.5">
            <span className="text-sf-label leading-[1.4] text-sf-muted">Как это выглядит</span>
            <span className="text-sf-note leading-[1.45]"><b>Отпуск</b>, 64 000 к 1 июля → по 8 000 в месяц, 25-го.</span>
            <span className="text-sf-note leading-[1.45]">Взносы стоят в плане, и «Свободно» в шапке сразу без них — откладывать не надо помнить.</span>
        </div>
    );
}

// ─── Страница «Цели» ─────────────────────────────────────────────────────────

/**
 * «Цели» (срез 6, пп. 6–9; S6-G1, на 1440 — S6-X1; новый человек — S6-G3): НЗ первой, цели по сроку, вне плана — в конце,
 * «Новая цель» под списком. Карточки «Свободно» здесь нет — число в шапке (Ц1–Ц5).
 */
export default function Funds({ refreshSignal }: { refreshSignal?: number }) {
    const [today] = useState(() => todayIso(new Date()));
    const [data, setData] = useState<FundsOverview | null>(null);
    const [loadFailed, setLoadFailed] = useState(false);
    const [showCreate, setShowCreate] = useState(false);
    const [transferFund, setTransferFund] = useState<TargetFund | null>(null);
    const [withdrawFund, setWithdrawFund] = useState<TargetFund | null>(null);
    /** Правка; `contributions` — открыта из «Поставить взносы» у цели без срока. */
    const [edit, setEdit] = useState<{ fund: TargetFund; contributions: boolean } | null>(null);
    const [contributeFund, setContributeFund] = useState<TargetFund | null>(null);
    /** «Свободно»: строка и вопрос «Отложить», подсказка нового человека. */
    const [pocket, setPocket] = useState<PocketResponse | null>(null);
    /** Плановые строки журнала до самого дальнего срока — из них взносы карточек; null — ещё не прочитаны. */
    const [events, setEvents] = useState<FinancialEvent[] | null>(null);
    const [hints, setHints] = useState<HintsSettings | null>(null);
    const [accounts, setAccounts] = useState<Account[]>([]);
    /** Лист НЗ: открыт ли и с «На своём счёте» ли (S4-G2). */
    const [nzSheet, setNzSheet] = useState<{ toAccount: boolean } | null>(null);
    /** «Отложить» в цель на счёте — форма «+» с ней (S4-G4). */
    const [saveTo, setSaveTo] = useState<TargetFund | null>(null);

    const load = useCallback(() => {
        setLoadFailed(false);
        fetchPocket().then(setPocket).catch(() => setPocket(null));
        return fetchFunds().then(d => {
            setData(d);
            // Взносы кончаются сроком цели: дальше него журнал не нужен.
            const until = d.funds.reduce((m, f) => (f.targetDate && f.targetDate > m ? f.targetDate : m), today);
            fetchEvents(today, until).then(setEvents).catch(() => setEvents(null));
        }).catch(() => setLoadFailed(true));
    }, [today]);
    useEffect(() => { load(); }, [load]);
    useEffect(() => { loadHints().then(setHints).catch(() => setHints(null)); }, []);
    // Счета нужны, только чтобы предложить цели лечь на реальный счёт (§3.3) и
    // подписать её карточку — страница без них работает, поэтому сбой не ломает экран.
    // Перечитываются с экраном: «Обновить остаток» меняет день обновления на карточке.
    const loadAccounts = useCallback(() => fetchAccounts().then(setAccounts).catch(() => setAccounts([])), []);
    useEffect(() => { loadAccounts(); }, [loadAccounts, refreshSignal]);

    // Фоновое обновление при добавлении через «+» и «Обновить остатки» (Ц24)
    useEffect(() => {
        if (refreshSignal) load();
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [refreshSignal]);

    // ANO-203: как в «Стратегии» — что случилось и что сделать; «Ошибка: Failed to fetch» не говорил ни того, ни другого.
    if (loadFailed) return (
        <div className="p-6 text-center font-sf">
            <p className="mb-3 text-sf-note">Не удалось загрузить цели</p>
            <Button size="s" onClick={() => load()}>Повторить</Button>
        </div>
    );
    if (!data) return <div className="animate-pulse p-6 text-center font-sf text-sf-muted">Загрузка…</div>;
    const nz = reserveOf(data.funds);
    const goals = data.funds.filter(f => !f.reserve);
    const planOf = (f: TargetFund) => (events ? contributionsOf(events, f.id, today) : undefined);
    const hint = emptyHint(pocket);
    const changeHints = (next: HintsSettings) => { setHints(next); saveHints(next); };
    const showHint = hint != null && hints != null && firstGoals(goals.length === 0, hints);

    return (
        <>
            <div className="px-sf-gutter pb-8 font-sf text-sf-ink">
                {showHint && (
                    <GoalsHint text={hint} onCreate={() => setShowCreate(true)}
                        onClose={() => changeHints(closeHint(hints, 'goals'))} onHideAll={() => changeHints(hideAllHints(hints))} />
                )}
                <div className="flex flex-col lg:grid lg:grid-cols-2 lg:items-start lg:gap-x-6">
                    {/* НЗ — первой (срез 4, п. 19) */}
                    {nz && (
                        <ReserveCard nz={nz} account={accounts.find(a => a.id === nz.accountId)}
                            onSheet={toAccount => setNzSheet({ toAccount })} onSave={setSaveTo} onWithdraw={setWithdrawFund} />
                    )}
                    {goals.length === 0 && <GoalsExample />}
                    {goalOrder(goals).map(fund => (
                        <FundCard
                            key={fund.id}
                            fund={fund}
                            account={accounts.find(a => a.id === fund.accountId)}
                            plan={planOf(fund)}
                            mainId={accounts.find(a => a.isDefault)?.id ?? null}
                            onTransfer={setTransferFund}
                            onSave={setSaveTo}
                            onWithdraw={setWithdrawFund}
                            onEdit={f => setEdit({ fund: f, contributions: false })}
                            onContribute={f => (f.targetDate ? setContributeFund(f) : setEdit({ fund: f, contributions: true }))}
                        />
                    ))}
                </div>
                <div className="flex flex-col">
                    <NewGoal onClick={() => setShowCreate(true)} />
                </div>
            </div>

            {showCreate && (
                <CreateFundModal
                    accounts={accounts}
                    funds={data.funds}
                    onClose={() => setShowCreate(false)}
                    onSuccess={() => { setShowCreate(false); load(); }}
                    onAccountAdded={a => setAccounts(prev => [...prev, a])}
                />
            )}

            <NzSheet open={nzSheet != null} toAccount={nzSheet?.toAccount} onOpenChange={v => { if (!v) setNzSheet(null); }}
                onSuccess={() => { load(); loadAccounts(); }} />

            {saveTo && (
                <QuickAddModal preset={{ type: 'FUND_TRANSFER', targetFundId: saveTo.id }}
                    onClose={() => setSaveTo(null)} onSuccess={load} />
            )}

            {transferFund && (
                <TransferModal
                    fund={transferFund}
                    pocket={pocket}
                    onClose={() => setTransferFund(null)}
                    onSuccess={() => { setTransferFund(null); load(); }}
                />
            )}

            {withdrawFund && (
                <WithdrawSheet fund={withdrawFund} onClose={() => setWithdrawFund(null)}
                    onSuccess={() => { setWithdrawFund(null); load(); loadAccounts(); }} />
            )}

            {contributeFund && (
                <ContributeSheet fund={contributeFund} onClose={() => setContributeFund(null)}
                    onSuccess={() => { setContributeFund(null); load(); }} />
            )}

            {edit && (
                <EditFundModal
                    fund={edit.fund}
                    plan={planOf(edit.fund)}
                    startContributions={edit.contributions}
                    accounts={accounts}
                    funds={data.funds}
                    onClose={() => setEdit(null)}
                    // ANO-198: удаление с «Вернуть в свободные» двигает свободные деньги, а правка суммы и срока — взносы.
                    onSuccess={() => { setEdit(null); load(); }}
                />
            )}
        </>
    );
}
