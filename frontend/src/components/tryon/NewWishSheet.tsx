import { useState } from 'react';
import { Button, Field } from '@/ds';
import FormSheet from '../FormSheet';
import { AmountInput, amountValue } from '../ui/amount-input';
import { createWishlistItem } from '../../api';
import { writeFailure } from '../../lib/writeFailure';

/**
 * «Новая хотелка» (срез 6, П25): имя, сумма выражением, срок — необязателен, хотелка «когда-нибудь». Вид — способом в
 * «Решить»: копить и частями выбираются там, а не здесь. Хотелка пишется одной записью — бэк сам ставит её в обсуждение
 * (ANO-34): отказ остаётся строкой, повтор безопасен.
 */
export default function NewWishSheet({ tomorrow, onCreated, onClose }: { tomorrow: string; onCreated: () => void; onClose: () => void }) {
    const [name, setName] = useState('');
    const [amount, setAmount] = useState('');
    const [date, setDate] = useState('');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const sum = amountValue(amount);
    const can = name.trim() !== '' && sum != null && sum > 0 && (date === '' || date >= tomorrow);

    const save = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!can) return;
        setBusy(true);
        setError(null);
        try {
            await createWishlistItem({ description: name.trim(), plannedAmount: sum, date: date || null });
            onCreated();
            onClose();
        } catch (err) {
            setError(writeFailure(err));   // ANO-245: текст бэка — по-английски
        } finally {
            setBusy(false);
        }
    };

    return (
        <FormSheet label="Новая хотелка" onClose={onClose}>
            <form onSubmit={save} className="flex flex-col gap-3">
                <span className="px-1 pr-8 text-[20px] font-semibold leading-tight">Новая хотелка</span>
                <Field placeholder="Что хочется" aria-label="Название" value={name} onChange={e => setName(e.target.value)} />
                <AmountInput placeholder="Сумма, ₽" aria-label="Сумма, ₽" value={amount} onChange={setAmount}
                    className="h-sf-tile rounded-sf-field border-0 bg-sf-plate px-3.5 text-sf-body" />
                <label className="flex flex-col gap-1">
                    <span className="px-1 text-sf-label text-sf-muted">Когда — можно не задавать</span>
                    <Field type="date" aria-label="Когда" min={tomorrow} value={date} onChange={e => setDate(e.target.value)} />
                </label>
                {error && <p className="text-sf-label text-sf-error">{error}</p>}
                <Button type="submit" disabled={!can || busy}>Добавить</Button>
            </form>
        </FormSheet>
    );
}
