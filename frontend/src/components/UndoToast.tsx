import { useEffect, useRef, useState } from 'react';
import { CalendarPlus, RefreshCw, Undo2 } from 'lucide-react';
import { cn } from '@/lib/utils';

/** Сколько строка стоит, если её не трогать. */
export const UNDO_TOAST_MS = 8000;

/**
 * Строка снизу после записи (S3-F3): что записано и что со «Свободно», «Отменить» удаляет только что записанное.
 * Сама уходит через несколько секунд. На телефоне — над капсулой, на 1440 — внизу экрана.
 *
 * После записи частями (S4-K2, решение 72) — ещё «Запланировать возвраты», если их нет, и «Обновить», если у человека
 * есть кредитка. Тогда «Отменить» — значком, как на доске: двум словам в строке на 390 места нет; с двумя кнопками
 * текст встаёт над ними.
 */
export default function UndoToast({ text, onUndo, onDone, onRefresh, onPlan }: {
    text: string;
    onUndo: () => Promise<unknown>;
    onDone: () => void;
    /** «Обновить кредитку» (S4-K2). */
    onRefresh?: () => void;
    /** «Запланировать возвраты» (решение 72). */
    onPlan?: () => void;
}) {
    const [busy, setBusy] = useState(false);
    const [failed, setFailed] = useState(false);
    // Родитель перерисовывается от перечитанных данных — срок строки от этого не начинается заново.
    const done = useRef(onDone);
    done.current = onDone;
    // Неудача срок не отменяет, а начинает заново: строка не повисает навсегда и не держит «+» закрытым (ревью Codex #235).
    useEffect(() => {
        if (busy) return;
        const t = setTimeout(() => done.current(), UNDO_TOAST_MS);
        return () => clearTimeout(t);
    }, [busy, failed]);
    const undo = () => {
        setBusy(true);
        onUndo().then(onDone, () => { setBusy(false); setFailed(true); });
    };
    const extra = onRefresh != null || onPlan != null;
    const pill = 'flex h-9 shrink-0 items-center gap-1.5 rounded-[18px] bg-white/15 px-3.5 text-sf-note font-semibold disabled:opacity-50';
    return (
        // z-40: выше контента и липкой шапки (z-30), но строго под модальными листами FormSheet и ExpectationSheet (z-50).
        <div role="status" className="fixed inset-x-4 bottom-[98px] z-40 mx-auto flex min-h-[52px] max-w-[480px] flex-wrap items-center justify-end gap-2.5 rounded-[18px] bg-sf-ink py-2 pl-4 pr-2 font-sf text-sf-page shadow-sf-raised lg:bottom-6">
            <span className={cn('min-w-0 flex-1 text-sf-note', onPlan && 'basis-full py-1')}>{failed ? 'Не отменилось — попробуйте ещё раз' : text}</span>
            {onPlan && (
                <button type="button" disabled={busy} onClick={onPlan} className={pill}>
                    <CalendarPlus size={15} strokeWidth={2} />Запланировать возвраты
                </button>
            )}
            {onRefresh && (
                <button type="button" disabled={busy} onClick={onRefresh} aria-label="Обновить кредитку" className={pill}>
                    <RefreshCw size={15} strokeWidth={2} />Обновить
                </button>
            )}
            <button type="button" disabled={busy} onClick={undo} aria-label={extra ? 'Отменить' : undefined}
                className={extra ? `${pill} px-2.5` : pill}>
                <Undo2 size={15} strokeWidth={2} />{!extra && 'Отменить'}
            </button>
        </div>
    );
}
