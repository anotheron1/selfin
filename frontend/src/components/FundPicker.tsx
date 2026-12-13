import { useEffect, useId, useRef, useState } from 'react';
import { ChevronDown, ChevronUp } from 'lucide-react';
import { cn } from '@/lib/utils';
import type { Account, TargetFund } from '../types/api';
import { fundCanExpand, fundOptionMeta, fundTriggerText } from '../lib/fundPicker';

/**
 * Компактный выбор копилки в форме «+» (вариант А): одна строка «В копилку · [название]» (44 px) с раскрываемой
 * плашкой `bg-sf-plate` (как `RepeatMenu`). На 390 px имя и подпись копилки в две строки, на 1440 px (`lg:`) —
 * в одну строку внутри модального окна `FormSheet` (480 px).
 *
 * Клавиатура: кнопка открывает/закрывает список; стрелки внутри `radiogroup` двигают выбор без закрытия списка;
 * Enter/Пробел и клик мышью подтверждают выбор и закрывают список; Esc закрывает список, не закрывая форму.
 */
export default function FundPicker({ funds, choices, accounts, value, onChange, initialOpen = false, open, onOpenChange }: {
    /** null — список ещё загружается. */
    funds: TargetFund[] | null;
    /** Доступные копилки (уже после `transferFundChoice` и `withCurrent` для правки). */
    choices: TargetFund[];
    accounts: Account[];
    value: string | undefined;
    onChange: (id: string) => void;
    /** Начальное раскрытие списка — для проверки разметки в тестах; по умолчанию закрыт. */
    initialOpen?: boolean;
    open?: boolean;
    onOpenChange?: (open: boolean) => void;
}) {
    const [ownOpen, setOwnOpen] = useState(initialOpen);
    const shown = open ?? ownOpen;
    const setOpen = (next: boolean) => {
        if (open === undefined) setOwnOpen(next);
        onOpenChange?.(next);
    };
    const listId = useId();
    const triggerRef = useRef<HTMLButtonElement>(null);
    const listRef = useRef<HTMLDivElement>(null);
    // Стрелки на нативных radio вызывают onChange: не закрываем список, пока человек листает клавиатурой.
    const arrowRef = useRef(false);

    const loaded = funds != null;
    const selected = choices.find(f => f.id === value);
    const expandable = fundCanExpand(loaded, choices, selected);
    const shownOpen = shown && expandable;
    const trigger = fundTriggerText({ loaded, choices, selected });

    useEffect(() => {
        if (!shownOpen) return;
        const root = listRef.current;
        if (!root) return;
        const target = root.querySelector<HTMLInputElement>('input[type="radio"]:checked')
            ?? root.querySelector<HTMLInputElement>('input[type="radio"]');
        target?.focus();
    }, [shownOpen]);

    const close = (returnFocus = false) => {
        setOpen(false);
        if (returnFocus) triggerRef.current?.focus();
    };

    const pick = (id: string, shouldClose: boolean) => {
        if (id !== value) onChange(id);
        if (shouldClose) close(true);
    };

    return (
        <div className="flex flex-col gap-1.5" onKeyDown={(e) => {
            if (shownOpen && e.key === 'Escape') {
                e.preventDefault();
                e.stopPropagation();
                close(true);
            }
        }}>
            {expandable ? (
                <button ref={triggerRef} type="button" aria-expanded={shownOpen} aria-controls={listId}
                    aria-label={`В копилку: ${trigger.text}`}
                    onClick={() => setOpen(!shownOpen)}
                    className="flex min-h-[44px] w-full items-center justify-between gap-2.5 rounded-sf-field bg-sf-chip px-3.5 text-left font-sf transition-colors hover:bg-sf-chip-hover active:bg-sf-chip-press outline-none focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sf-accent">
                    <span className="shrink-0 text-sf-note text-sf-muted">В копилку</span>
                    <span className="flex min-w-0 flex-1 items-center justify-end gap-1.5">
                        <span className={cn('truncate text-sf-body', trigger.placeholder ? 'text-sf-muted' : 'font-medium text-sf-ink')}>
                            {trigger.text}
                        </span>
                        {shownOpen
                            ? <ChevronUp size={16} strokeWidth={2} className="shrink-0 text-sf-muted" />
                            : <ChevronDown size={16} strokeWidth={2} className="shrink-0 text-sf-muted" />}
                    </span>
                </button>
            ) : (
                <div className="flex min-h-[44px] w-full items-center justify-between gap-2.5 rounded-sf-field bg-sf-chip/70 px-3.5 font-sf">
                    <span className="shrink-0 text-sf-note text-sf-muted">В копилку</span>
                    <span className={cn('min-w-0 truncate text-sf-body', trigger.placeholder ? 'text-sf-muted' : 'font-medium text-sf-ink')}>
                        {trigger.text}
                    </span>
                </div>
            )}

            {shownOpen && (
                <div ref={listRef} id={listId} role="radiogroup" aria-label="В какую копилку"
                    onPointerDown={() => { arrowRef.current = false; }}
                    className="flex max-h-56 flex-col gap-0.5 overflow-y-auto rounded-[20px] bg-sf-plate p-1.5 lg:max-h-64">
                    {choices.map((f) => {
                        const meta = fundOptionMeta(f, accounts);
                        const checked = f.id === value;
                        return (
                            <label key={f.id}
                                onClick={(e) => {
                                    // Клик по уже выбранной копилке onChange не вызовет — закрываем список здесь.
                                    if (e.detail > 0 && checked) close(true);
                                }}
                                className={cn(
                                    'flex min-h-[44px] cursor-pointer items-center gap-2.5 rounded-sf-field px-3 py-2 transition-colors',
                                    checked ? 'bg-sf-page shadow-sf-raised' : 'hover:bg-sf-page/60',
                                )}>
                                <input type="radio" name="fund" value={f.id} checked={checked}
                                    onKeyDown={(e) => {
                                        if (e.key === 'ArrowDown' || e.key === 'ArrowUp' || e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
                                            arrowRef.current = true;
                                        } else if (e.key === 'Enter' || e.key === ' ') {
                                            e.preventDefault();
                                            pick(f.id, true);
                                        }
                                    }}
                                    onChange={() => {
                                        const fromArrows = arrowRef.current;
                                        arrowRef.current = false;
                                        pick(f.id, !fromArrows);
                                    }}
                                    className="peer sr-only" />
                                <span aria-hidden="true"
                                    className="flex size-[18px] shrink-0 items-center justify-center rounded-full border-2 border-sf-muted peer-checked:border-sf-accent peer-checked:[&>span]:bg-sf-accent peer-focus-visible:outline peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-sf-accent">
                                    <span className="size-2 rounded-full" />
                                </span>
                                <span className="flex min-w-0 flex-1 flex-col lg:flex-row lg:items-center lg:justify-between lg:gap-3">
                                    <span className={cn('truncate text-sf-body', checked && 'font-semibold text-sf-ink')}>{f.name}</span>
                                    {meta && <span className="truncate text-sf-label text-sf-muted tabular-nums lg:shrink-0">{meta}</span>}
                                </span>
                            </label>
                        );
                    })}
                </div>
            )}
        </div>
    );
}

