import { useEffect, useState } from 'react';
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogFooter } from './ui/dialog';
import { Button } from './ui/button';
import type { FinancialEvent, ScopeEnum } from '../types/api';
import { deleteRecurringCopy } from '../lib/eventCard';

interface Props {
    open: boolean;
    onClose: () => void;
    onConfirm: (scope: ScopeEnum) => void;
    event?: FinancialEvent;
    /** Открыт из формы правки, где уже есть выбор «Изменить» — объясняем, почему выбор отдельный. */
    fromEdit?: boolean;
}

export default function DeleteRecurringDialog({ open, onClose, onConfirm, event, fromEdit }: Props) {
    const [scope, setScope] = useState<ScopeEnum>('FOLLOWING');
    const copy = deleteRecurringCopy(event, fromEdit);

    useEffect(() => {
        if (open) setScope('FOLLOWING');
    }, [open]);

    return (
        <Dialog open={open} onOpenChange={(o) => !o && onClose()}>
            <DialogContent className="max-w-[calc(100vw-2rem)] font-sf text-sf-ink sm:max-w-lg">
                <DialogHeader>
                    <DialogTitle>{copy.title}</DialogTitle>
                </DialogHeader>
                <div className="space-y-3 py-1">
                    {copy.scopeNote && (
                        <p className="text-sf-label text-sf-muted">{copy.scopeNote}</p>
                    )}
                    <div className="space-y-2" role="radiogroup" aria-label={copy.title}>
                        {copy.options.map((opt) => (
                            <label key={opt.value}
                                className={`flex items-start gap-2.5 rounded-sf-field border border-sf-rule px-3 py-2.5 text-sm ${opt.disabled ? 'opacity-60' : 'cursor-pointer'}`}>
                                <input type="radio" name="delete-recurring-scope" value={opt.value}
                                    disabled={opt.disabled}
                                    checked={scope === opt.value}
                                    onChange={() => setScope(opt.value)}
                                    className="mt-1 shrink-0" />
                                <span className="flex flex-col gap-0.5">
                                    <span className="font-medium leading-snug">{opt.label}</span>
                                    <span className="text-sf-label text-sf-muted">{opt.detail}</span>
                                </span>
                            </label>
                        ))}
                    </div>
                    <p className="text-sf-label text-sf-muted">
                        {copy.preservedNote}
                    </p>
                </div>
                <DialogFooter>
                    <Button variant="ghost" onClick={onClose}>Отмена</Button>
                    <Button onClick={() => onConfirm(scope)} variant="destructive">Удалить</Button>
                </DialogFooter>
            </DialogContent>
        </Dialog>
    );
}
