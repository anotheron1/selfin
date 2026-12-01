/**
 * «Частями» в форме «+» и строка после записи (срез 4, пп. 17–18; доски S4-K1, S4-K2; решение 72). Лист — Radix Dialog
 * на портале, на сервере он не рисуется: здесь подменён простым div. Нажатия проверяет стенд; связку «Свободно» с
 * вопросом, срока с планом возвратов и отметки с запросом держит исходник. Правила — lib/quickAdd.ts.
 */
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { ReactNode } from 'react';
import { WORDS } from '../lib/moneyCard';

vi.mock('./FormSheet', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
const { default: QuickAddModal } = await import('./Fab');
const { default: UndoToast } = await import('./UndoToast');

const src = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8').split('\r\n').join('\n');
const FAB = src('./Fab.tsx');
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ');

describe('форма «+»: галочка «Частями» (S4-K1, решение 72)', () => {
    it('у нового расхода — галочка рядом с «Расход | Доход»; у дохода — нет; срока до отметки нет', () => {
        const html = text(renderToStaticMarkup(<QuickAddModal onClose={() => {}} onSuccess={() => {}} />));
        expect(html).toContain('Расход Доход Частями');
        expect(html).not.toContain('вернёшь за');
        expect(renderToStaticMarkup(<QuickAddModal preset={{ type: 'INCOME' }} onClose={() => {}} onSuccess={() => {}} />))
            .not.toContain('Частями');
    });
    it('вопрос — по «Свободно» из /pocket и сдвигу обычной записью, отметка — одним касанием той же галочки', () => {
        expect(FAB).toContain('free: Number(p.pocket),');
        expect(FAB).toContain("offered: creditShown, isNew: !ev, record: main === 'record', onCredit, free: pocket?.free ?? null, delta: effect?.delta ?? null,");
        expect(FAB).toContain("{asks ? 'Частями?' : 'Частями'}");
        expect(FAB).toContain('note={overFree ? CREDIT_OVER_NOTE : undefined}');
        expect(FAB).toMatch(/<Flag ask=\{asks\} checked=\{onCredit\} onChange=\{\(e\) => setOnCredit\(e\.target\.checked\)\}>/);
        expect(FAB).toContain("isNew: !ev, record: main === 'record', credit, asks, transfer, amount, effect, returns: returnsState(term, returns, own),");
    });
    it('срок — у новой записи с отметкой и «Записать»; «своё» — по сколько и до когда', () => {
        expect(FAB).toContain("const returnsShown = !ev && credit && main === 'record';");
        expect(FAB).toContain('const own = { per: amountValue(ownPer), end: ownEnd || null };');
        expect(FAB).toContain('? returnsOf({ amount, date, today, term, own }) : null;');
        expect(FAB).toContain("options={[...TERMS.map(n => ({ value: String(n), label: n === 12 ? '12 мес' : String(n) })), { value: 'own', label: 'своё' }]}");
    });
    it('отметка уходит только с «Записать»; правка шлёт её, только если галочка предложена', () => {
        expect(FAB).toContain('priority: kind, rawInput, onCredit: credit || undefined,');
        expect(FAB).toContain('onCredit: creditShown ? onCredit : undefined,');
    });
    it('со сроком — вторая запись: план с повтором бронью в категории покупки; «Отменить» снимает обе, план — всю серию', () => {
        expect(FAB).toContain("date: returns.first, categoryId: chosen!.id, type: 'EXPENSE', plannedAmount: returns.per,");
        expect(FAB).toContain("priority: 'HIGH', description: `${name} — возврат`, recurring: returnsRecurring(returns),");
        expect(FAB).toContain("undo: async () => { await gone(deleteEvent(plan.id, 'ALL')); await deleteEvent(made.id); },");
    });
    it('без срока или возвраты не записались — строка зовёт их запланировать; «Обновить» — только у кого кредитка', () => {
        expect(FAB).toContain("const card = accounts.some(a => a.kind === 'CREDIT');");
        expect(FAB).toContain('if (!returns) setWritten({ text: creditWritten(name, amount), undo, credit: card, replan: true });');
        expect(FAB).toContain('setWritten({ text: returnsFailed(name, amount), undo, credit: card, replan: true });');
        expect(FAB).toContain('onPlan={written.replan ? planReturns : undefined}');
        expect(FAB).toContain('onRefresh={written.credit ? () => { openUpdateBalances(); onClose(); } : undefined}');
    });
    it('«Запланировать возвраты» — та же форма планом с повтором бронью, через месяц после покупки', () => {
        expect(FAB).toContain('const first = firstReturn(date, today);');
        expect(FAB).toContain('setReturnDay({ date: first, day: Number(date.slice(8)) });');
        // Число повтора — число покупки, пока дату первого возврата не тронули (мелочь 1 ревью #262).
        expect(FAB).toContain('const repeatDay = returnDay?.date === date ? returnDay.day : undefined;');
        expect(FAB).toContain('repeatOf(repeat!.frequency, date, repeat!.endDate, repeatDay)');
        expect(FAB).toContain('repeatLabel(repeat!.frequency, date, repeatDay)');
        expect(FAB).toContain("label: repeatLabel('MONTHLY', date, day)");
        expect(FAB).toContain("setKind('HIGH');");
        expect(FAB).toContain("setRepeat({ frequency: 'MONTHLY', endDate: null });");
    });
});

describe('строка после записи частями (S4-K2, решение 72)', () => {
    it('«Обновить» — лист «Обновить остатки»; «Отменить» — значком', () => {
        const html = renderToStaticMarkup(<UndoToast text="Частями: Ремонт" onUndo={async () => {}} onDone={() => {}} onRefresh={() => {}} />);
        expect(html).toContain('aria-label="Обновить кредитку"');
        expect(text(html)).toContain('Обновить');
        expect(html).toContain('aria-label="Отменить"');
        expect(text(html)).not.toContain('Отменить');
        expect(src('../pages/Budget.tsx'))
            .toContain('onRefresh={written.credit ? () => { openUpdateBalances(); setWritten(null); } : undefined}');
    });
    it('«Запланировать возвраты» — словами, «Обновить» второй, «Отменить» значком', () => {
        const html = text(renderToStaticMarkup(<UndoToast text="Частями: Ремонт" onUndo={async () => {}} onDone={() => {}}
            onPlan={() => {}} onRefresh={() => {}} />));
        expect(html).toContain('Частями: Ремонт Запланировать возвраты Обновить');
        expect(html).not.toContain('Отменить');
    });
    it('обычная запись — прежняя строка: «Отменить» словом, других кнопок нет', () => {
        const html = renderToStaticMarkup(<UndoToast text="Записано" onUndo={async () => {}} onDone={() => {}} />);
        expect(text(html)).toContain('Отменить');
        expect(html).not.toContain('Обновить');
        expect(html).not.toContain('Запланировать');
    });
});

describe('«+» во время строки после записи (п. 17 решения 73)', () => {
    it('новая форма сменой ключа; закрывает только своя', () => {
        const app = src('../App.tsx');
        expect(app).toContain('onAdd={() => setAdding(n => n + 1)}');
        expect(app).toContain('{adding > 0 && <QuickAddModal key={adding} onClose={() => setAdding(n => (n === adding ? 0 : n))}');
    });
});

describe('правило кредитки (решение 72)', () => {
    it('одной строкой в листе добавления и в листе кредитки', () => {
        expect(WORDS.creditRule).toBe('Возвращаешь в том же месяце — записывай траты как обычно. «Частями» — только то, что отдаёшь несколькими возвратами.');
        expect(src('./money/AddCardSheet.tsx')).toContain('{WORDS.creditRule}');
        expect(src('./money/CardSheet.tsx')).toContain("{view === 'credit' && open !== 'edit' && <p className=\"px-1 text-sf-label text-sf-muted\">{WORDS.creditRule}</p>}");
    });
});
