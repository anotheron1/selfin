/**
 * Компактный выбор копилки в форме «+» (вариант А): одна строка «В копилку · [название]» и раскрываемая плашка на
 * 390 и 1440 px. Проверяет состояния 0 / 1 / много копилок, длинные имена, доступность комментария/даты/кнопок,
 * сохранение текущей копилки при правке и клавиатурный контракт.
 */
import { readFileSync } from 'node:fs';
import type { ReactNode } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { Account, FinancialEvent, TargetFund } from '../types/api';
import FundPicker from './FundPicker';

vi.mock('./FormSheet', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
const { default: QuickAddModal } = await import('./Fab');

const fund = (id: string, name: string, over: Partial<TargetFund> = {}): TargetFund => ({
    id, name, targetAmount: null, currentBalance: 0, accountId: null, status: 'FUNDING',
    priority: 100, targetDate: null, estimatedCompletionDate: null, purchaseType: 'SAVINGS',
    creditRate: null, creditTermMonths: null, wishlistStatus: null, reserve: false, ...over,
});
const acc = (id: string, name: string) => ({ id, name, kind: 'DEPOSIT' }) as Account;
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&nbsp;|\u00a0/g, ' ').replace(/\s+/g, ' ');

describe('FundPicker (вариант А: 390 и 1440)', () => {
    const F1 = fund('f1', 'Отпуск', { accountId: 'a1', currentBalance: 16000, targetAmount: 64000 });
    const F2 = fund('f2', 'Очень длинное название копилки на большой ремонт кухни и ванной комнаты', { currentBalance: 12000, targetAmount: 150000 });
    const MANY = Array.from({ length: 10 }, (_, i) => fund(`m${i}`, `Копилка ${i + 1}`, { currentBalance: (i + 1) * 1000 }));

    it('1 доступная копилка (автовыбор): одна компактная строка без раскрытия и без лишней стрелки', () => {
        const html = renderToStaticMarkup(
            <FundPicker funds={[F1]} choices={[F1]} accounts={[acc('a1', 'Вклад')]} value="f1" onChange={() => {}} />);
        expect(text(html)).toContain('В копилку Отпуск');
        expect(html).not.toContain('aria-expanded');
        expect(html).not.toContain('role="radiogroup"');
    });

    it('несколько копилок без выбора: одна строка «Выбери копилку» (свёрнута), длинное имя обрезается truncate', () => {
        const collapsed = renderToStaticMarkup(
            <FundPicker funds={[F1, F2]} choices={[F1, F2]} accounts={[acc('a1', 'Вклад')]} value={undefined} onChange={() => {}} />);
        expect(collapsed).toContain('aria-expanded="false"');
        expect(text(collapsed)).toContain('В копилку Выбери копилку');
        expect(collapsed).not.toContain('role="radiogroup"');

        const selectedLong = renderToStaticMarkup(
            <FundPicker funds={[F1, F2]} choices={[F1, F2]} accounts={[]} value="f2" onChange={() => {}} />);
        expect(selectedLong).toContain('min-w-0');
        expect(selectedLong).toContain('truncate');
        expect(text(selectedLong)).toContain(F2.name);
    });

    it('раскрытый список на 390 и 1440: radiogroup с прокруткой, длинные имена truncate, прогресс и счёт, 1440 в одну строку', () => {
        const html = renderToStaticMarkup(
            <FundPicker funds={[F1, F2, ...MANY]} choices={[F1, F2, ...MANY]} accounts={[acc('a1', 'Вклад')]}
                value="f1" onChange={() => {}} initialOpen />);
        expect(html).toContain('aria-expanded="true"');
        expect(html).toContain('role="radiogroup"');
        expect(html).toContain('aria-label="В какую копилку"');
        expect(html).toContain('max-h-56');
        expect(html).toContain('overflow-y-auto');
        expect(html).toContain('lg:max-h-64');
        expect(html).toContain('lg:flex-row lg:items-center lg:justify-between');
        expect(html).toMatch(/<input(?=[^>]*type="radio")(?=[^>]*name="fund")(?=[^>]*value="f1")(?=[^>]*checked="")[^>]*>/);
        expect(text(html)).toContain('Вклад · 16 000 из 64 000 ₽');
        expect(text(html)).toContain('12 000 из 150 000 ₽');
        expect(text(html)).toContain('Копилка 10');
    });

    it('пустой список и загрузка: понятные подписи без сломанной кнопки', () => {
        const loading = renderToStaticMarkup(<FundPicker funds={null} choices={[]} accounts={[]} value={undefined} onChange={() => {}} />);
        expect(text(loading)).toContain('В копилку Загрузка…');
        expect(loading).not.toContain('aria-expanded');

        const empty = renderToStaticMarkup(<FundPicker funds={[]} choices={[]} accounts={[]} value={undefined} onChange={() => {}} />);
        expect(text(empty)).toContain('В копилку Нет доступных копилок');
        expect(empty).not.toContain('aria-expanded');
    });

    it('в форме «+» при «Накоплении» доступны строка выбора копилки, комментарий, дата и кнопки записи', () => {
        const html = renderToStaticMarkup(
            <QuickAddModal preset={{ type: 'FUND_TRANSFER' }} onClose={() => {}} onSuccess={() => {}} />);
        const t = text(html);
        expect(t).toContain('В копилку');
        expect(html).toContain('Комментарий (необязательно)');
        expect(t).toContain('Сегодня');
        expect(t).toContain('Запланировать');
        expect(t).toContain('Отложить');
        // Без выбранной копилки и суммы отправка закрыта.
        expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Отложить<\/button>/);
    });

    it('правка плана перевода показывает выбор копилки и комментарий; правка факта — скрывает выбор копилки', () => {
        const base: FinancialEvent = {
            id: 'e1', date: '2026-11-12', categoryId: 'sav', categoryName: 'Накопление', type: 'FUND_TRANSFER',
            plannedAmount: 5000, factAmount: null, status: 'PLANNED', priority: 'MEDIUM', description: 'с премии',
            rawInput: null, createdAt: '2026-11-12T09:00:00', targetFundId: 'f1', targetFundName: 'Отпуск',
            eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0, linkedFactsAmount: null, parentPlanDescription: null,
        };
        const planHtml = renderToStaticMarkup(<QuickAddModal edit={{ event: base, scope: 'THIS' }} onClose={() => {}} onSuccess={() => {}} />);
        expect(text(planHtml)).toContain('В копилку');
        expect(planHtml).toContain('Комментарий (необязательно)');
        expect(text(planHtml)).toContain('Сохранить');

        const factHtml = renderToStaticMarkup(
            <QuickAddModal edit={{ event: { ...base, eventKind: 'FACT', plannedAmount: null, factAmount: 5000, status: 'EXECUTED' }, scope: 'THIS' }}
                onClose={() => {}} onSuccess={() => {}} />);
        expect(text(factHtml)).not.toContain('В копилку');
        expect(factHtml).toContain('Комментарий (необязательно)');
        expect(text(factHtml)).toContain('Сохранить');
    });

    it('клавиатура, закрытие после выбора, автовыбор одной копилки и ON_MAIN_NOTE закреплены в исходнике', () => {
        const picker = readFileSync(new URL('./FundPicker.tsx', import.meta.url), 'utf8');
        // Esc закрывает только список, не закрывая FormSheet; Enter/Пробел и клик закрывают и возвращают фокус.
        expect(picker).toContain("if (shownOpen && e.key === 'Escape')");
        expect(picker).toContain('e.stopPropagation();');
        expect(picker).toContain("e.key === 'ArrowDown' || e.key === 'ArrowUp'");
        expect(picker).toContain("e.key === 'Enter' || e.key === ' '");
        expect(picker).toContain('if (e.detail > 0 && checked) close(true);');
        expect(picker).toContain('pick(f.id, !fromArrows);');
        expect(picker).toContain('triggerRef.current?.focus();');

        const fab = readFileSync(new URL('./Fab.tsx', import.meta.url), 'utf8');
        const sheet = readFileSync(new URL('./FormSheet.tsx', import.meta.url), 'utf8');
        expect(fab).toContain('autoFundId(fundChoices, rawFundId)');
        expect(fab).toContain('withCurrent(openFunds, funds ?? [], rawFundId)');
        expect(fab).toContain('open={fundPickerOpen} onOpenChange={setFundPickerOpen}');
        expect(fab).toContain('onEscapeKeyDown={fundPickerOpen ? (e) => { e.preventDefault(); setFundPickerOpen(false); } : undefined}');
        expect(sheet).toContain('onEscapeKeyDown={onEscapeKeyDown}');
        expect(fab).toContain('{onMain > 0 && <p className="-mt-1 px-1 text-sf-label text-sf-muted">{ON_MAIN_NOTE}</p>}');
    });
});

