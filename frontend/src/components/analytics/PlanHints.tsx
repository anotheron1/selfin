import { useEffect, useState } from 'react';
import { Button, Field, Plate } from '@/ds';
import { createPlanWithFact, fetchAnalyticsReport, fetchEvents, fetchMultiMonthReport, fetchPocket, updateEvent } from '../../api';
import FormSheet from '../FormSheet';
import { amountValue } from '../ui/amount-input';
import { AttemptKeys } from '../../lib/attemptKey';
import { planEditDto } from '../../lib/eventCard';
import { fmtDayShort, fmtNum, fmtRub } from '../../lib/format';
import { EVERY } from '../../lib/journalSections';
import { datesWord } from '../../lib/monthTotals';
import {
    addMonth, hintLine, planHints, putShifts, roundAround, roundUsual, seriesFrom, shownHints, WEEKS_IN_MONTH, type PlanHint,
} from '../../lib/planHints';
import { addMonths, repeatOf, trajectoryShift } from '../../lib/quickAdd';
import { writeFailure } from '../../lib/writeFailure';
import type { AnalyticsReport, FinancialEvent, MultiMonthReport, PocketResponse } from '../../types/api';

/**
 * Подсказка к плану (П8 спринта 9, спека 3.2; доски P8-A1, P8-X1, P8-S1): плашка «План на ноябрь», строка подсказки и
 * лист «<Категория> — по плану». Правило — lib/planHints. Лист категории «По месяцам» (спека 4.4) берёт отсюда же
 * `loadPlanHints`, `HintRow` и `PutSheet`: та же строка, тот же лист, та же запись.
 */

export interface PlanHintsData {
    /** Последний прошедший месяц — у него подсказки; его же имя у «Не сейчас» (`plan-YYYY-MM`). */
    month: string;
    hints: PlanHint[];
    /** Строки от 1-го числа идущего месяца на год вперёд — для листа: с какой строки и что со «Свободно». */
    ahead: FinancialEvent[];
}

const lastDay = (month: string) => `${month}-${new Date(+month.slice(0, 4), +month.slice(5, 7), 0).getDate()}`;

/**
 * Подсказки последнего прошедшего месяца. Отчёт месяца, его записи и отчёт по месяцам за три месяца до него — если уже
 * прочитаны, не читаются второй раз («Итоги» их грузят сами).
 */
export async function loadPlanHints(today: string,
    known?: { report: AnalyticsReport; events: FinancialEvent[]; multi: MultiMonthReport }): Promise<PlanHintsData> {
    const month = addMonth(today.slice(0, 7), -1);
    const [report, events, multi, ahead] = await Promise.all([
        known?.report ?? fetchAnalyticsReport(`${month}-01`),
        known?.events ?? fetchEvents(`${month}-01`, lastDay(month)),
        known?.multi ?? fetchMultiMonthReport(`${addMonth(month, -3)}-01`, lastDay(addMonth(month, -1))),
        fetchEvents(`${today.slice(0, 7)}-01`, addMonths(today, 12)),
    ]);
    return { month, hints: planHints({ month, today, report, events, ahead, multi }), ahead };
}

/** Строка подсказки: категория, «обычно ~… по плану …» и кнопка в единицах серии. */
export function HintRow({ hint, onPut }: { hint: PlanHint; onPut: () => void }) {
    const line = hintLine(hint, fmtNum);
    return (
        <div className="flex items-center gap-3 py-2">
            <span className="flex min-w-0 flex-1 flex-col">
                <span className="text-sf-body">{hint.category}</span>
                <span className="text-sf-label text-sf-muted">{line.note}</span>
            </span>
            <Button variant="soft" size="s" className="shrink-0" onClick={onPut}>{line.button}</Button>
        </div>
    );
}

/**
 * «План на ноябрь» — после итога у последнего прошедшего месяца. Видно три подсказки, остальные — «и ещё …», раскрываются
 * на месте. «Не сейчас» скрывает плашку до следующего месяца.
 */
export function PlanHintsPlate({ title, hints, onPut, onLater }: {
    title: string; hints: PlanHint[]; onPut: (hint: PlanHint) => void; onLater: () => void;
}) {
    const [open, setOpen] = useState(false);
    const { shown, more } = shownHints(hints);
    return (
        <Plate className="flex flex-col lg:px-[18px]">
            <div className="flex items-center justify-between gap-3">
                <h2 className="flex min-h-[26px] items-center text-sf-button font-semibold">{title}</h2>
                <button type="button" onClick={onLater} className="shrink-0 text-sf-note text-sf-muted hover:text-sf-ink">Не сейчас</button>
            </div>
            <p className="mb-1 text-sf-label text-sf-muted">сколько обычно уходит — и сколько стоит в плане. Решаешь ты</p>
            {(open ? hints : shown).map(h => <HintRow key={h.category} hint={h} onPut={() => onPut(h)} />)}
            {!open && more && (
                <button type="button" onClick={() => setOpen(true)} className="self-start py-1.5 text-left text-sf-label text-sf-muted hover:text-sf-ink">
                    {more} ›
                </button>
            )}
        </Plate>
    );
}

const FROM = ['с воскресенья', 'с понедельника', 'со вторника', 'со среды', 'с четверга', 'с пятницы', 'с субботы'];
const weekday = (iso: string) => new Date(+iso.slice(0, 4), +iso.slice(5, 7) - 1, +iso.slice(8, 10)).getDay();
const monthWord = (month: string) => new Date(+month.slice(0, 4), +month.slice(5, 7) - 1, 1).toLocaleDateString('ru-RU', { month: 'long' });

function Part({ label, children }: { label: string; children: React.ReactNode }) {
    return (
        <div className="flex flex-col gap-0.5 border-b border-sf-rule px-1 pb-3">
            <span className="text-sf-label text-sf-muted">{label}</span>
            {children}
        </div>
    );
}

/**
 * Лист «<Категория> — по плану» (P8-S1). Серия — правка «Этот и дальше» с ближайшей строки, как в журнале; без плана —
 * новая ежемесячная серия ожидания с 1-го числа следующего месяца, как план с повтором из формы «+». Что станет со
 * «Свободно» — арифметика движка по строкам (lib/planHints `putShifts`). После записи экраны перечитываются сами
 * (событие записи api/client).
 */
export function PutSheet({ hint, ahead, today, onClose }: { hint: PlanHint; ahead: FinancialEvent[]; today: string; onClose: () => void }) {
    const [raw, setRaw] = useState(String(hint.amount));
    const [pocket, setPocket] = useState<PocketResponse | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [attempts] = useState(() => new AttemptKeys());
    useEffect(() => { fetchPocket().then(setPocket).catch(() => {}); }, []);

    const amount = amountValue(raw);
    const ok = amount != null && amount > 0;
    const row = hint.row;
    const weekly = row?.recurringFrequency === 'WEEKLY';
    const from = seriesFrom(hint, ahead, today);
    const end = pocket?.horizon.endDate;
    const free = pocket && end && ok ? (() => {
        const before = Number(pocket.pocket);
        return { before, after: before + trajectoryShift(pocket.trajectory, end, putShifts({ hint, amount, ahead, today, horizonEnd: end })) };
    })() : null;

    const put = async () => {
        if (!ok) return;
        setBusy(true);
        setError(null);
        try {
            if (row) {
                await updateEvent(row.id, planEditDto(row, {
                    date: row.date!, categoryId: row.categoryId, type: 'EXPENSE', amount, kind: row.priority,
                    description: row.description ?? '', endDate: row.recurringEndDate ?? null, scope: 'FOLLOWING',
                }), 'FOLLOWING');
            } else {
                await createPlanWithFact(attempts, {
                    date: from.first, categoryId: hint.categoryId, type: 'EXPENSE', plannedAmount: amount, priority: 'MEDIUM',
                    recurring: repeatOf('MONTHLY', from.first, null),
                });
            }
            onClose();
        } catch (err) {
            console.error('Подсказка к плану не записалась:', err);
            setError(writeFailure(err));
            setBusy(false);
        }
    };

    return (
        <FormSheet label={`${hint.category} — по плану`} onClose={onClose}>
            <div className="flex flex-col gap-0.5 px-1 pr-10">
                <span className="text-sf-button font-semibold">{hint.category} — по плану</span>
                <span className="text-sf-note text-sf-muted">ожидание · {row ? (weekly ? EVERY[weekday(row.date!)] : 'каждый месяц') : 'без плана'}</span>
            </div>
            <Part label="Сейчас в плане">
                {row ? (
                    <>
                        <span className="text-sf-body">по {fmtNum(hint.current!)} {weekly ? 'в неделю' : 'в месяц'}</span>
                        {weekly && <span className="text-sf-label text-sf-muted">около {fmtNum(roundAround(hint.current! * WEEKS_IN_MONTH))} в месяц</span>}
                    </>
                ) : <span className="text-sf-body">нет</span>}
            </Part>
            <Part label="Обычно уходит">
                <span className="text-sf-body">около {fmtNum(roundUsual(hint.usual.avg))} в месяц</span>
                <span className="text-sf-label text-sf-muted">{hint.usual.months.map(m => `${monthWord(m.month)} — ${fmtNum(m.amount)}`).join(', ')}</span>
            </Part>
            <Part label="Поставить">
                <div className="flex items-center gap-3">
                    <Field look="amount" aria-label="Сколько поставить" inputMode="decimal" autoComplete="off" className="w-[150px]"
                        value={raw} onChange={(e) => setRaw(e.target.value)} invalid={raw.trim() !== '' && !ok} />
                    <span className="text-sf-body">₽ {weekly ? 'в неделю' : 'в месяц'}</span>
                </div>
                {weekly && ok && <span className="text-sf-label text-sf-muted">около {fmtNum(roundAround(amount * WEEKS_IN_MONTH))} в месяц</span>}
            </Part>
            <Part label="С какой строки">
                {row ? (
                    <>
                        <span className="text-sf-body">{weekly ? `${FROM[weekday(from.first)]} ` : 'с '}{fmtDayShort(from.first)} — и дальше</span>
                        {from.past.length > 0 && (
                            <span className="text-sf-label text-sf-muted">
                                {from.past.length === 1 ? 'прошедшую' : 'прошедшие'} {datesWord(from.past, today)} не трогаем
                            </span>
                        )}
                    </>
                ) : <span className="text-sf-body">с {fmtDayShort(from.first)}, каждый месяц</span>}
            </Part>
            {free && (
                <div className="flex items-center justify-between gap-3 rounded-sf-plate bg-sf-plate px-4 py-3">
                    <span className="text-sf-note text-sf-muted">Свободно до {fmtDayShort(end!)}</span>
                    <span className="text-right text-sf-body tabular-nums">
                        {Math.round(free.after) === Math.round(free.before)
                            ? (row ? 'не изменится' : `не изменится — начнётся с ${fmtDayShort(from.first)}`)
                            : <>{fmtNum(Math.round(free.before))} → <b className="font-semibold">{fmtRub(free.after)}</b></>}
                    </span>
                </div>
            )}
            {error && <p role="alert" className="px-1 text-sf-note text-sf-error">{error}</p>}
            <Button className="mt-2 w-full" disabled={!ok || busy} onClick={put}>Поставить</Button>
            <Button variant="text" className="self-center" onClick={onClose}>Не сейчас</Button>
        </FormSheet>
    );
}
