import { Link } from 'react-router-dom';
import { List, Repeat } from 'lucide-react';
import { buttonVariants, Money } from '@/ds';
import { cn } from '@/lib/utils';
import FormSheet from '../FormSheet';
import type { MonthSheet as Sheet, SheetLine } from '../../lib/years';

/**
 * Лист месяца «На годы вперёд» (срез 6, п. 21; S6-YM) — бывшая подсказка месяца (Г4, Г6, Г7): на картах на конец и
 * разброс; придёт и уйдёт по категориям, повтор — значком, прогноз — «~» и словом; капитал — есть и должен; журнал
 * этого месяца. На 390 — снизу, на 1440 — окном посередине, как карточка журнала.
 */
function Total({ label, amount, className }: { label: string; amount: string; className?: string }) {
    return (
        <div className={cn('flex items-baseline justify-between gap-2.5 text-sf-note font-semibold', className)}>
            <span>{label}</span><span className="whitespace-nowrap tabular-nums">{amount}</span>
        </div>
    );
}

function Line({ l }: { l: SheetLine }) {
    return (
        <div className="flex items-baseline gap-2 py-1.5 text-sf-control">
            <span className="flex min-w-0 flex-1 items-center gap-1.5">
                {l.repeat && <span role="img" aria-label="повторяется" className="flex shrink-0 text-sf-muted"><Repeat size={12} strokeWidth={2} aria-hidden="true" /></span>}
                <span className="truncate">{l.name}</span>
                {l.sub && <span className="text-sf-label text-sf-muted">{l.sub}</span>}
            </span>
            <span className="whitespace-nowrap tabular-nums">{l.amount}</span>
        </div>
    );
}

export default function MonthSheet({ sheet, onClose }: { sheet: Sheet; onClose: () => void }) {
    return (
        <FormSheet label={sheet.title} onClose={onClose} focusSheet>
            <span className="px-1 pr-8 text-[20px] font-semibold leading-tight">{sheet.title}</span>
            <div className={cn('flex flex-col gap-0.5 rounded-[18px] px-3.5 py-3', sheet.sand ? 'bg-sf-kind-ozh-bg' : 'bg-sf-plate')}>
                <div className="flex items-baseline justify-between gap-3">
                    <span className="text-sf-body">На картах на конец</span>
                    <Money value={sheet.cards} size="s" />
                </div>
                {sheet.note && <span className={cn('text-sf-label', sheet.sand ? 'text-sf-kind-ozh' : 'text-sf-muted')}>{sheet.note}</span>}
            </div>
            <div className="flex flex-col px-1">
                <Total label="Придёт" amount={sheet.income.total} className="pt-1" />
                {sheet.income.items.map(l => <Line key={l.name} l={l} />)}
                <Total label="Уйдёт" amount={sheet.expense.total} className="pt-2.5" />
                {sheet.expense.items.map(l => <Line key={`${l.name}${l.sub ?? ''}`} l={l} />)}
                <Total label="Капитал" amount={sheet.capital.total} className="pt-2.5" />
                <Line l={{ name: 'Есть', amount: sheet.capital.have, sub: null, repeat: false }} />
                <Line l={{ name: 'Должен', amount: sheet.capital.owe, sub: null, repeat: false }} />
            </div>
            <Link to={sheet.journal.to} className={cn(buttonVariants({ variant: 'soft' }), 'w-full gap-2')}>
                <List size={18} strokeWidth={1.8} aria-hidden="true" />{sheet.journal.label}
            </Link>
        </FormSheet>
    );
}
