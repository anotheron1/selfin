import { useEffect, useState } from 'react';
import {
    fetchCategories,
    fetchCheckpoints, createCheckpoint, updateCheckpoint, deleteCheckpoint,
    fetchAccounts,
    fetchForecastReadiness,
} from '../api';
import type { Account, BalanceCheckpoint, Category, ForecastReadiness } from '../types/api';
import CategoriesSection from '../components/CategoriesSection';
import HintsSection from '../components/HintsSection';
import SignOutSection from '../components/SignOutSection';
import { Plus, Pencil, Trash2, Check, X } from 'lucide-react';
import { ScrollArea } from '../components/ui/scroll-area';
import { AmountInput, amountValue } from '../components/ui/amount-input';
import { Choices, Field, IconButton, Plate } from '@/ds';
import { latestAllowedIso } from '../lib/factDate';
import { chooseTheme, onOtherTabChoice, readChoice, THEME_CHOICES, type ThemeChoice } from '../lib/theme';

/** Сумма с калькулятором (ANO-33) видом поля Field: та же высота, плашка и кольцо фокуса. */
const AMOUNT = 'h-sf-tile rounded-sf-field border-0 bg-sf-plate px-3.5 font-sf text-sf-body text-sf-ink ring-offset-0 placeholder:text-sf-muted focus-visible:ring-0 focus-visible:shadow-[inset_0_0_0_2px_var(--sf-accent)]';
const today = () => latestAllowedIso(new Date());

export default function Settings() {
    // --- Categories ---
    const [categories, setCategories] = useState<Category[]>([]);
    /** ANO-80: когда прогноз станет доступен — чтобы «включил, а пусто» не читалось как поломка. */
    const [readiness, setReadiness] = useState<ForecastReadiness | null>(null);

    // --- Accounts (ANO-9) ---
    const [accounts, setAccounts] = useState<Account[]>([]);

    // --- Balance Checkpoints ---
    const [checkpoints, setCheckpoints] = useState<BalanceCheckpoint[]>([]);
    const [cpDate, setCpDate] = useState(today());
    const [cpAmount, setCpAmount] = useState('');
    const [cpAccountId, setCpAccountId] = useState('');
    const [editingId, setEditingId] = useState<string | null>(null);
    const [editDate, setEditDate] = useState('');
    const [editAmount, setEditAmount] = useState('');

    // --- Тема (решение 85): у браузера, не у учётной записи ---
    const [theme, setTheme] = useState<ThemeChoice>(readChoice);
    // Сменили в другой вкладке — отметка здесь та же, иначе нажатие на уже отмеченное ничего не меняло бы.
    useEffect(() => onOtherTabChoice(setTheme), []);

    // --- Toast ---
    const [toastMsg, setToastMsg] = useState<string | null>(null);
    const showToast = (msg: string) => {
        setToastMsg(msg);
        setTimeout(() => setToastMsg(null), 3000);
    };

    const load = () => fetchCategories().then(setCategories);
    const loadReadiness = () => fetchForecastReadiness().then(setReadiness);
    const loadCheckpoints = () => fetchCheckpoints().then(setCheckpoints);
    const loadAccounts = () => fetchAccounts().then(setAccounts);

    // Счета — только выбор в записи остатка ниже; сами карты — на «Деньгах» (срез 4, задача 3.5).
    useEffect(() => { load(); loadCheckpoints(); loadAccounts(); loadReadiness(); }, []);

    // --- Checkpoint handlers ---
    const handleCreateCheckpoint = async (e: React.FormEvent) => {
        e.preventDefault();
        const amount = amountValue(cpAmount) ?? NaN;   // ANO-33
        if (!cpDate || isNaN(amount) || amount < 0) return;
        // Пустой cpAccountId уходит как undefined: бэкенд посадит остаток на счёт-приёмник.
        await createCheckpoint({ date: cpDate, amount, accountId: cpAccountId || undefined });
        setCpDate(today());
        setCpAmount('');
        loadCheckpoints();
        showToast('Баланс сохранён');
    };

    const startEdit = (cp: BalanceCheckpoint) => {
        setEditingId(cp.id);
        setEditDate(cp.date);
        setEditAmount(String(cp.amount));
    };

    const cancelEdit = () => setEditingId(null);

    const handleUpdate = async (id: string) => {
        const amount = amountValue(editAmount) ?? NaN;   // ANO-33
        if (!editDate || isNaN(amount) || amount < 0) return;
        await updateCheckpoint(id, { date: editDate, amount });
        setEditingId(null);
        loadCheckpoints();
        showToast('Запись обновлена');
    };

    const handleDelete = async (id: string) => {
        await deleteCheckpoint(id);
        loadCheckpoints();
        showToast('Запись удалена');
    };

    const fmtDate = (d: string) =>
        new Date(d + 'T00:00:00').toLocaleDateString('ru-RU', { day: 'numeric', month: 'short', year: 'numeric' });

    const fmtAmount = (n: number) =>
        n.toLocaleString('ru-RU', { minimumFractionDigits: 0, maximumFractionDigits: 2 });

    return (
        <>
        <ScrollArea>
            <div className="flex flex-col gap-7 px-5 py-6 font-sf text-sf-ink">
                <h1 className="text-[22px] font-medium leading-tight">Настройки</h1>

                {/* Тема (решение 85) и подсказки первого дня на «Сегодня» (срез 2, п. 12) — как выглядит selfin. */}
                <Plate className="flex flex-col gap-2 py-3">
                    <span className="text-sf-body">Тема</span>
                    {/* Чипами, а не сегментом: «Как в системе» в треть плашки на 390 не влезает одной строкой. */}
                    <Choices name="theme" label="Тема" look="chip" options={THEME_CHOICES} value={theme}
                        onChange={v => { chooseTheme(v as ThemeChoice); setTheme(v as ThemeChoice); }} />
                    <div className="mt-1 border-t border-sf-rule" />
                    <HintsSection />
                </Plate>

                {/* Баланс счёта */}
                <section className="flex flex-col gap-2.5">
                    <h2 className="text-sf-button font-semibold">Баланс счёта</h2>
                    <p className="text-sf-note text-sf-muted">
                        Зафиксируй реальный остаток на счёте — от этой точки считается текущий баланс и прогноз
                    </p>

                    {/* Форма добавления */}
                    <form onSubmit={handleCreateCheckpoint} className="flex flex-col gap-2">
                        <div className="flex items-start gap-2">
                            <Field type="date" aria-label="Дата остатка" value={cpDate} max={today()}
                                onChange={e => setCpDate(e.target.value)} className="w-[150px] shrink-0 px-3" />
                            <div className="min-w-0 flex-1">
                                <AmountInput value={cpAmount} onChange={setCpAmount} placeholder="Сумма, ₽" aria-label="Сумма, ₽"
                                    className={AMOUNT} />
                            </div>
                            <IconButton type="submit" variant="accent" aria-label="Сохранить остаток">
                                <Plus size={20} />
                            </IconButton>
                        </div>
                        {/* Счёт спрашиваем только когда их больше одного: с одним выбирать нечего,
                            и лишнее поле сломало бы обещание «ввод остатка — один клик». */}
                        {accounts.length > 1 && (
                            <select value={cpAccountId} onChange={e => setCpAccountId(e.target.value)} aria-label="Счёт"
                                className="h-sf-tile w-full rounded-sf-field bg-sf-plate px-3 text-sf-body text-sf-ink outline-none focus-visible:shadow-[inset_0_0_0_2px_var(--sf-accent)]">
                                <option value="">Счёт по умолчанию</option>
                                {accounts.map(a => (
                                    <option key={a.id} value={a.id}>
                                        {a.name}{a.kind === 'CREDIT' ? ' — доступный остаток' : ''}
                                    </option>
                                ))}
                            </select>
                        )}
                    </form>

                    {/* История */}
                    {checkpoints.length === 0 ? (
                        <p className="py-1 text-sf-note text-sf-muted">Записей пока нет</p>
                    ) : (
                        <ul className="flex flex-col">
                            {checkpoints.map(cp => editingId === cp.id ? (
                                /* Правка на месте */
                                <li key={cp.id} className="flex items-center gap-2 border-b border-sf-rule py-2">
                                    <Field type="date" aria-label="Дата остатка" value={editDate} max={today()}
                                        onChange={e => setEditDate(e.target.value)} className="w-[150px] shrink-0 px-3" />
                                    <Field type="number" aria-label="Сумма, ₽" value={editAmount} min="0" step="0.01"
                                        onChange={e => setEditAmount(e.target.value)} className="flex-1" />
                                    <IconButton variant="accent" aria-label="Сохранить" onClick={() => handleUpdate(cp.id)}>
                                        <Check size={18} />
                                    </IconButton>
                                    <IconButton aria-label="Отменить" onClick={cancelEdit} className="text-sf-muted">
                                        <X size={18} />
                                    </IconButton>
                                </li>
                            ) : (
                                /* Строка просмотра */
                                <li key={cp.id} className="flex min-h-[52px] items-center gap-1 border-b border-sf-rule">
                                    <span className="min-w-0 flex-1 py-2">
                                        <span className="text-sf-body tabular-nums">{fmtAmount(cp.amount)} ₽</span>
                                        <span className="ml-2 text-sf-label text-sf-muted">на {fmtDate(cp.date)}</span>
                                        {/* Имя счёта — только когда счетов больше одного:
                                            иначе это шум, повторяющий одно и то же в каждой строке. */}
                                        {accounts.length > 1 && (
                                            <span className="ml-2 text-sf-label text-sf-muted">· {cp.accountName}</span>
                                        )}
                                        {/* Дрейф интервала (ANO-15): незаписанные потоки с прошлого якоря */}
                                        {cp.drift != null && (
                                            <span className="ml-2 whitespace-nowrap rounded-sf-pill bg-sf-chip px-1.5 py-0.5 text-[10px] text-sf-muted"
                                                // ANO-123: дрейф — мера учёта, а не приговор; красный
                                                // на нём говорил бы «ты не записал» (правила 5, 12).
                                                title={`selfin насчитал ${fmtAmount(cp.computedBalance ?? 0)} ₽ от прошлого якоря`}>
                                                дрейф {cp.drift > 0 ? '+' : ''}{fmtAmount(cp.drift)} ₽
                                            </span>
                                        )}
                                    </span>
                                    <IconButton aria-label="Изменить" onClick={() => startEdit(cp)} className="size-9 text-sf-muted">
                                        <Pencil size={15} />
                                    </IconButton>
                                    <IconButton aria-label="Удалить" onClick={() => handleDelete(cp.id)} className="size-9 text-sf-muted">
                                        <Trash2 size={15} />
                                    </IconButton>
                                </li>
                            ))}
                        </ul>
                    )}
                </section>

                {/* Категории (срез 3, п. 15): «Расходы | Доходы», прогноз галочкой, правило у «Новая категория». */}
                <CategoriesSection categories={categories} readiness={readiness} onChanged={load} showToast={showToast} />

                <SignOutSection />
            </div>
        </ScrollArea>

        {/* Строка после записи — видом строки «Отменить» (UndoToast), без кнопки. */}
        {toastMsg && (
            <div role="status" className="fixed inset-x-4 bottom-[98px] z-40 mx-auto w-fit max-w-[480px] rounded-[18px] bg-sf-ink px-4 py-3 font-sf text-sf-note text-sf-page shadow-sf-raised lg:bottom-6">
                {toastMsg}
            </div>
        )}
        </>
    );
}
