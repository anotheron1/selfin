/**
 * Карточка и правка той же формой (срез 3 пп. 16–18; доски S3-E2a, S3-E2b, S3-E1a, S3-E1b). Лист — Radix Dialog на
 * портале, на сервере он не рисуется: здесь подменён простым div, содержимое — настоящее.
 */
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { ReactNode } from 'react';
import type { FinancialEvent, ScopeEnum } from '../../types/api';
import type { QuickClose } from '../../lib/quickClose';

vi.mock('../FormSheet', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
// Запросы «Ещё раз сегодня» — подменены: что уходит на сервер и что пишет строка снизу.
const api = vi.hoisted(() => ({
    fetchPocket: vi.fn(), fetchFactPreview: vi.fn(), createStandaloneFact: vi.fn(), deleteEvent: vi.fn(), transferToFund: vi.fn(),
    fetchAccounts: vi.fn(),
}));
vi.mock('../../api', async (orig) => ({ ...(await orig<object>()), ...api }));
const { default: EventCard, writeDuplicate } = await import('./EventCard');
const { AttemptKeys } = await import('../../lib/attemptKey');
const { fmtRub } = await import('../../lib/format');
const { default: QuickAddModal } = await import('../Fab');
const { default: PlanFactSheet } = await import('../PlanFactSheet');

const ev = (over: Partial<FinancialEvent>): FinancialEvent => ({
    id: 'e', date: '2026-11-12', categoryId: 'c', categoryName: 'Жильё и быт', type: 'EXPENSE', plannedAmount: 25000,
    factAmount: null, status: 'PLANNED', priority: 'HIGH', description: 'Аренда', rawInput: null,
    createdAt: '2026-11-01T09:00:00', eventKind: 'PLAN', parentEventId: null, linkedFactsCount: 0,
    linkedFactsAmount: null, parentPlanDescription: null, ...over,
});
const SERIES = ev({
    recurringRuleId: 'r', recurringFrequency: 'MONTHLY', recurringDayOfMonth: 12, recurringStartDate: '2026-03-12', recurringEndDate: null,
});
const FACT = ev({
    eventKind: 'FACT', status: 'EXPENSE' as never, factAmount: 1240, plannedAmount: null, priority: 'MEDIUM', categoryName: 'Продукты',
    description: 'Пятёрочка', parentEventId: 'p', parentPlanPriority: 'MEDIUM', parentPlanDescription: 'Продукты',
});
const TODAY = '2026-11-12';
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&nbsp;| /g, ' ').replace(/\s+/g, ' ');
const card = (e: FinancialEvent, pay?: QuickClose) => text(renderToStaticMarkup(
    <EventCard event={e} today={TODAY} pay={pay} onClose={() => {}} onEdit={() => {}} onPaid={() => {}} onOwn={() => {}} onWritten={() => {}} />));
const form = (e: FinancialEvent, scope: ScopeEnum = 'FOLLOWING') => renderToStaticMarkup(
    <QuickAddModal edit={{ event: e, scope }} onClose={() => {}} onSuccess={() => {}} />);

describe('«Частями» в карточке и правке (срез 4, п. 18)', () => {
    const OWN = { ...FACT, parentEventId: null, parentPlanPriority: null, parentPlanDescription: null };
    it('отмеченная запись — строка «Частями»; без отметки строки нет', () => {
        expect(card({ ...OWN, onCredit: true })).toContain('Частями да');
        expect(card(OWN)).not.toContain('Частями');
    });
    it('правка расхода без плана — галочка с отметкой записи; у записи к плану и у дохода галочки нет', () => {
        expect(form({ ...OWN, onCredit: true })).toMatch(new RegExp('type="checkbox"[^>]*checked=""[^>]*/>.*Частями'));
        expect(form(OWN)).not.toMatch(new RegExp('type="checkbox"[^>]*checked=""'));
        expect(form(OWN)).toContain('Частями');
        expect(form(FACT)).not.toContain('Частями');
        expect(form({ ...OWN, type: 'INCOME' })).not.toContain('Частями');
    });
});

describe('карточка записи (S3-E2a)', () => {
    const t = card(FACT);
    it('что это, строки, что с ней случилось', () => {
        expect(t).toContain('Пятёрочка');
        expect(t).toContain('запись · трата');
        expect(t).toContain('1 240');
        for (const k of ['Категория Продукты', 'Дата сегодня, 12 нояб.', 'Название Пятёрочка', 'Вид ожидание']) expect(t).toContain(k);
        expect(t).toContain('Встала к ожиданию «Продукты».');
    });
    it('корзина, «Изменить», «Ещё раз сегодня»; «Оплачено» и серии нет', () => {
        expect(renderToStaticMarkup(<EventCard event={FACT} today={TODAY} onClose={() => {}} onEdit={() => {}} onPaid={() => {}}
            onOwn={() => {}} onWritten={() => {}} />)).toContain('aria-label="Удалить запись"');
        expect(t).toContain('Изменить');
        expect(t).toContain('Ещё раз сегодня');
        expect(t).not.toContain('Оплачено');
        expect(t).not.toContain('Закончить серию');
    });
});

describe('карточка: доход и перевод', () => {
    it('доход — «+» и «доход»; перевод — «в копилку», имя копилки не подменяется комментарием', () => {
        const inc = card({ ...FACT, type: 'INCOME', factAmount: 75000, parentEventId: null });
        expect(inc).toContain('запись · доход');
        expect(inc).toContain('+75 000');
        const trFact = card({ ...FACT, parentEventId: null, type: 'FUND_TRANSFER', targetFundName: 'Отпуск', description: 'с премии' });
        expect(trFact).toContain('Отпуск');
        expect(trFact).toContain('запись · в копилку');
        expect(trFact).toContain('Комментарий с премии');
        const legacy = card({ ...FACT, parentEventId: null, type: 'FUND_TRANSFER', targetFundName: 'Египет', description: 'В копилку: Отпуск' });
        expect(legacy).toContain('Комментарий В копилку: Отпуск');
        const trPlan = card(ev({ type: 'FUND_TRANSFER', targetFundName: 'Отпуск', description: 'на билеты', priority: 'MEDIUM' }));
        expect(trPlan).toContain('Отпуск');
        expect(trPlan).toContain('Комментарий на билеты');
    });
});

describe('карточка плана из серии (S3-E2b)', () => {
    const tap: QuickClose = { kind: 'tap', amount: 25000, date: TODAY };
    const t = card(SERIES, tap);
    it('«Оплачено | своё», когда дата наступила', () => {
        expect(t).toContain('Оплачено');
        expect(t).toContain('своё');
        expect(t).toContain('план · бронь · сегодня, 12 нояб.');
    });
    it('серия целиком: правило, с какой даты, без конца, три даты дальше', () => {
        expect(t).toContain('Каждый месяц, 12-го');
        expect(t).toContain('с 12 мар. 2026, без конца · дальше:');
        for (const d of ['12 дек.', '12 янв.', '12 февр.']) expect(t).toContain(d);
        expect(t).toContain('Изменить серию');
        expect(t).toContain('Закончить серию');
    });
    it('«Удалить этот платёж», «Пропустить», «Изменить этот»', () => {
        const html = renderToStaticMarkup(<EventCard event={SERIES} today={TODAY} pay={tap} onClose={() => {}} onEdit={() => {}}
            onPaid={() => {}} onOwn={() => {}} onWritten={() => {}} />);
        expect(html).toContain('aria-label="Удалить этот платёж"');
        expect(t).toContain('Пропустить');
        expect(t).toContain('Изменить этот');
    });
    it('дата впереди — оплаты нет', () => {
        expect(card(SERIES, { kind: 'none' } as QuickClose)).not.toContain('Оплачено');
        expect(card(SERIES)).not.toContain('Оплачено');
    });
    it('последний платёж серии — «это последний платёж», закончить нечего', () => {
        const last = card({ ...SERIES, recurringEndDate: '2026-11-12' });
        expect(last).toContain('это последний платёж');
        expect(last).not.toContain('дальше:');
    });
    it('план без серии — «Изменить», без «Пропустить» и блока серии', () => {
        const one = card(ev({}));
        expect(one).toContain('Изменить');
        expect(one).not.toContain('Изменить этот');
        expect(one).not.toContain('Пропустить');
        expect(one).not.toContain('Каждый месяц');
    });
});

describe('правка той же формой (S3-E1a, S3-E1b)', () => {
    it('дата записи — не позже сегодня, у плана — любая', () => {
        expect(form(FACT)).toMatch(/type="date"[^>]*max="\d{4}-\d{2}-\d{2}"/);
        expect(form(SERIES)).not.toMatch(/type="date"[^>]*max=/);
    });
    it('запись: «Сохранить», «Ещё раз», корзина; кнопок по дате и типа нет', () => {
        const html = form(FACT);
        expect(html).toContain('Сохранить');
        expect(html).toContain('Ещё раз');
        expect(html).toContain('aria-label="Удалить запись"');
        expect(text(html)).toMatch(/Запись · 12 нояб\./);
        expect(html).not.toContain('Запланировать');
        expect(html).not.toContain('Расход или доход');
        expect(html).not.toContain('Изменить</span>');
    });
    it('план из серии: «Изменить: Только этот | Этот и дальше | Всю серию», открытый scope выбран', () => {
        const html = form(SERIES, 'ALL');
        for (const s of ['Только этот', 'Этот и дальше', 'Всю серию']) expect(html).toContain(s);
        expect(html).toContain('checked="" value="ALL"');
        expect(html).toContain('aria-label="Удалить план"');
        expect(html).not.toContain('Ещё раз');
        expect(text(html)).toContain('План · повторяется');
    });
    it('«Только этот» — повтора в форме нет: меняется одна строка', () => {
        expect(form(SERIES, 'THIS')).not.toContain('Каждый месяц');
        expect(form(SERIES, 'FOLLOWING')).toContain('Каждый месяц, 12-го');
    });
    it('план без серии — ни повтора, ни «Изменить: …»', () => {
        const one = form(ev({}));
        expect(one).not.toContain('Только этот');
        expect(one).not.toContain('Каждый месяц');
        expect(text(one)).toContain('План · 12 нояб.');
    });
    it('перевод-план — тип не правится, поле комментария видно с maxLength=255 (общий расход без maxLength)', () => {
        const trPlan = form(ev({ type: 'FUND_TRANSFER', targetFundId: 'f', targetFundName: 'Отпуск', description: 'на билеты' }));
        expect(trPlan).not.toContain('Расход или доход');
        expect(trPlan).toContain('Комментарий (необязательно)');
        expect(trPlan).toContain('maxLength="255"');
        expect(trPlan).toContain('value="на билеты"');
        const trLegacy = form({ ...FACT, parentEventId: null, type: 'FUND_TRANSFER', targetFundId: 'f', targetFundName: 'Египет', description: 'В копилку: Отпуск' });
        expect(trLegacy).toContain('Комментарий (необязательно)');
        expect(trLegacy).toContain('maxLength="255"');
        expect(trLegacy).toContain('В копилку: Отпуск');
        const expense = form(ev({}));
        expect(expense).toContain('Расход или доход');
        expect(expense).not.toContain('maxLength="255"');
    });
    it('факт к плану перевода (PlanFactSheet): предзаполняет комментарий плана, maxLength=255 только у перевода', () => {
        const html = renderToStaticMarkup(
            <PlanFactSheet plan={ev({ type: 'FUND_TRANSFER', targetFundId: 'f', targetFundName: 'Отпуск', description: 'на билеты', priority: 'MEDIUM' })}
                name="Отпуск" onClose={() => {}} onCreated={() => {}} />);
        expect(html).toContain('Комментарий (необязательно)');
        expect(html).toContain('maxLength="255"');
        expect(html).toContain('value="на билеты"');
        const expense = renderToStaticMarkup(
            <PlanFactSheet plan={ev({ description: 'Аренда' })} name="Аренда" onClose={() => {}} onCreated={() => {}} />);
        expect(expense).toContain('Название транзакции (необязательно)');
        expect(expense).not.toContain('maxLength="255"');
        expect(expense).not.toContain('value="Аренда"');
    });
    it('строка 28 февр. серии 31-го — повтор подписан по правилу', () => {
        expect(form({ ...SERIES, date: '2027-02-28', recurringDayOfMonth: 31 })).toContain('Каждый месяц, 31-го');
    });
    it('еженедельная серия — карточка и форма правки показывают «Каждую неделю, по средам»', () => {
        const weekly = ev({
            date: '2026-12-02', recurringRuleId: 'rw', recurringFrequency: 'WEEKLY',
            recurringDayOfMonth: 2, recurringDayOfWeek: 3, recurringStartDate: '2026-12-02', recurringEndDate: null,
        });
        expect(card(weekly)).toContain('Каждую неделю, по средам');
        expect(form(weekly, 'FOLLOWING')).toContain('Каждую неделю, по средам');
    });
    it('сумма и название заполнены', () => {
        const html = form(SERIES);
        expect(html).toContain('value="25000"');
        expect(form(FACT)).toContain('value="1240"');
        expect(html).toContain('value="Аренда"');
    });
    it('сумма выражением — в поле выражение: правка даты его не сотрёт; не сходится с суммой — число', () => {
        expect(form({ ...SERIES, rawInput: '20000+5000' })).toContain('value="20000+5000"');
        expect(form({ ...FACT, rawInput: '1000+240' })).toContain('value="1000+240"');
        expect(form({ ...SERIES, rawInput: '1+1' })).toContain('value="25000"');
    });
    it('вид — с пояснением, у строки с экрана «Хотелки» — заперт', () => {
        expect(form(SERIES)).toContain('сумма и дата известны заранее');
        const wish = form(ev({ priority: 'LOW', wishlistStatus: 'FIXED' }));
        expect(wish).toContain('характер не меняется');
        expect(wish).toMatch(/<input(?=[^>]*name="kind")(?=[^>]*checked="")(?=[^>]*disabled="")[^>]*value="LOW"/);
    });
});

/** «Ещё раз сегодня» (п. 17): POST /events/facts с полями образца; строка снизу — что со «Свободно», «Отменить». */
describe('writeDuplicate', () => {
    const POCKET = { checkpointDate: '2026-11-01', horizon: { endDate: '2026-11-25', label: 'до 25 нояб.' }, trajectory: [] };
    it('пишет копию сегодняшним числом; строка — по ответу fact-preview до записи; «Отменить» снимает её', async () => {
        api.fetchPocket.mockResolvedValue(POCKET);
        api.fetchFactPreview.mockResolvedValue(undefined);
        api.createStandaloneFact.mockResolvedValue({ id: 'new' });
        api.deleteEvent.mockResolvedValue(undefined);
        const w = await writeDuplicate({ ...FACT, date: '2026-11-05' }, TODAY, new AttemptKeys());
        expect(api.fetchFactPreview).toHaveBeenCalledWith({ categoryId: 'c', date: TODAY, type: 'EXPENSE', priority: 'MEDIUM' });
        expect(api.createStandaloneFact.mock.calls[0][1]).toMatchObject({ date: TODAY, factAmount: 1240, categoryId: 'c' });
        expect(w.text).toBe('Записано: Пятёрочка, 1 240 ₽. «Свободно» меньше на 1 240 ₽.'.replace(/ (?=\d{3}|₽)/g, '\u00a0'));
        await w.undo();
        expect(api.deleteEvent).toHaveBeenCalledWith('new');
    });
    it('«частями» — копия с отметкой, строка S4-K2, «Обновить кредитку» — если она есть, «Отменить» снимает её', async () => {
        api.fetchAccounts.mockResolvedValue([{ kind: 'DEBIT' }, { kind: 'CREDIT' }]);
        api.createStandaloneFact.mockClear();
        api.fetchFactPreview.mockClear();
        api.createStandaloneFact.mockResolvedValue({ id: 'credit' });
        api.deleteEvent.mockResolvedValue(undefined);
        const w = await writeDuplicate({ ...FACT, parentEventId: null, onCredit: true, description: 'Ремонт', factAmount: 250000 },
            TODAY, new AttemptKeys());
        expect(api.createStandaloneFact.mock.calls[0][1]).toMatchObject({ date: TODAY, factAmount: 250000, onCredit: true });
        expect(api.fetchFactPreview).not.toHaveBeenCalled();
        expect(w.credit).toBe(true);
        expect(w.text).toBe(`Частями: Ремонт, ${fmtRub(250000)}. «Свободно» не изменилось.`);
        await w.undo();
        expect(api.deleteEvent).toHaveBeenCalledWith('credit');
    });
    it('«частями» без кредитки или без ответа о картах — «Обновить кредитку» нет', async () => {
        api.createStandaloneFact.mockResolvedValue({ id: 'credit' });
        const dup = () => writeDuplicate({ ...FACT, parentEventId: null, onCredit: true, factAmount: 250000 }, TODAY, new AttemptKeys());
        api.fetchAccounts.mockResolvedValue([{ kind: 'DEBIT' }]);
        expect((await dup()).credit).toBe(false);
        api.fetchAccounts.mockRejectedValue(new Error('сеть'));
        expect((await dup()).credit).toBe(false);
    });
    it('строка ожидания не пришла — про «Свободно» молчит', async () => {
        api.fetchPocket.mockResolvedValue(POCKET);
        api.fetchFactPreview.mockRejectedValue(new Error('сеть'));
        api.createStandaloneFact.mockResolvedValue({ id: 'new' });
        expect((await writeDuplicate(FACT, TODAY, new AttemptKeys())).text).not.toContain('Свободно');
    });
    it('перевод в копилку переносит любой пользовательский текст и отменяет точный id из ответа', async () => {
        api.transferToFund.mockResolvedValue({ transferEventId: 't-exact' });
        const legacy = await writeDuplicate({ ...FACT, parentEventId: null, type: 'FUND_TRANSFER', targetFundId: 'f', targetFundName: 'Отпуск', description: 'В копилку: Отпуск' }, TODAY, new AttemptKeys());
        expect(api.transferToFund.mock.calls.at(-1)?.slice(1)).toEqual(['f', 1240, true, undefined, TODAY, 'В копилку: Отпуск']);
        await legacy.undo();
        expect(api.deleteEvent).toHaveBeenCalledWith('t-exact');
        await writeDuplicate({ ...FACT, parentEventId: null, type: 'FUND_TRANSFER', targetFundId: 'f', targetFundName: 'Отпуск', description: 'с премии' }, TODAY, new AttemptKeys());
        expect(api.transferToFund.mock.calls.at(-1)?.slice(1)).toEqual(['f', 1240, true, undefined, TODAY, 'с премии']);
    });
});

describe('сторожа по исходнику: нажатия проверяет стенд', () => {
    const fab = readFileSync(new URL('../Fab.tsx', import.meta.url), 'utf8');
    const page = readFileSync(new URL('../../pages/Budget.tsx', import.meta.url), 'utf8');
    it('правка — свои чипы категорий (editChips), строки о «Свободно» нет', () => {
        expect(fab).toContain('const chips = ev ? editChips(categoryChips(categories ?? [], type), ev, type, categories != null)');
        expect(fab).toContain('const effectOf = (action: FormAction) => !ev && pocket && canSubmit');
    });
    it('правка плана — PUT со своим scope у серии, «Только этот» у разовой', () => {
        expect(fab).toContain("}), series ? scope : 'THIS');");
    });
    it('карточка — по перечитанной строке: оплата в другой вкладке видна, снятая строка закрывает', () => {
        expect(page).toMatch(/const inMonth = events\.find\(e => e\.id === card\.id\) \?\? after\.find\(e => e\.id === card\.id\) \?\? before\.find\(e => e\.id === card\.id\);\s*const inFound = found\.result\?\.rows\.find\(e => e\.id === card\.id\);\s*const live = inMonth \?\? inFound \?\? \(farPlan\?\.id === card\.id \? farPlan : undefined\);/);
        expect(page).toContain('if (!live) return null;');
        expect(page).toContain('quickClose(live, allowedToday, anchorDate)');
    });
    it('запись-перевод в удалённую копилку сохраняется: копилку PATCH не правит, выбор ей не нужен', () => {
        expect(fab).toContain('fundId: fact ? fundId : fund?.id });');
    });
    it('нажатие на строку журнала — карточка, не форма', () => {
        expect(page).toContain('onRow: setCard,');
        expect(page).not.toContain('EditEventSheet');
    });
    it('бронь из «По брони «…»» другого месяца не перечитывается — «Оплачено» у неё занято (решение 73, п. 11)', () => {
        expect(page).toContain('const held = guard.held(live.id) || (!inMonth && !(inFound && found.fresh));');
    });
    it('«По брони «…»» ищет бронь в месяце и найденном, иначе — в журнале вокруг даты записи, не поиском', () => {
        // Поиск не отдаёт брони, закрытые записями целиком (settledByFacts) — стенд 01.12: «Не удалось загрузить».
        expect(page).toContain('const near = [...events, ...after, ...before, ...(found.result?.rows ?? [])].find(e => e.id === id);');
        expect(page).toContain('const { from, to } = planWindow(f);');
        expect(page).toContain('return fetchEvents(from, to).then(rows => {');
        expect(page).toContain('const plan = rows.find(e => e.id === id);');
        expect(page).toContain('setCard(c => (c?.id === f.id ? plan : c));');
        expect(page).toContain('onOpenPlan={() => openPlan(live)}');
    });
});

describe('«По брони «…»» открывает карточку брони (решение 73, п. 11)', () => {
    const BY_BRON = { ...FACT, priority: 'HIGH' as const, parentPlanPriority: 'HIGH' as const, parentPlanDescription: 'Аренда' };
    const withOpen = (e: FinancialEvent) => renderToStaticMarkup(
        <EventCard event={e} today={TODAY} onClose={() => {}} onEdit={() => {}} onPaid={() => {}} onOwn={() => {}}
            onWritten={() => {}} onOpenPlan={() => Promise.resolve(true)} />);
    it('у записи по брони строка — кнопка со стрелкой; у записи к ожиданию — просто строка', () => {
        expect(withOpen(BY_BRON)).toMatch(/<button[^>]*>По брони «Аренда»\.<svg/);
        expect(withOpen(FACT)).not.toMatch(/<button[^>]*>Встала к ожиданию/);
        expect(text(withOpen(FACT))).toContain('Встала к ожиданию «Продукты».');
    });
    it('карточка брони: дата, сумма, «оплачено» без разницы с планом, серия', () => {
        const t = card({ ...SERIES, linkedFactsCount: 1, linkedFactsAmount: 23600 });
        expect(t).toContain('план · бронь · сегодня, 12 нояб. · оплачено 23 600');
        expect(t).toContain('25 000 ₽');
        expect(t).toContain('Каждый месяц, 12-го');
        expect(t).not.toMatch(/недоплат|переплат|осталось|разниц/i);
    });
});

describe('бронь в карточке записи (П3, решение 83)', () => {
    const BOOKED = { ...FACT, priority: 'HIGH' as const, parentPlanPriority: 'HIGH' as const, parentPlanDescription: 'Аренда' };
    it('запись по брони — «отвязать» рядом с «По брони «…»»; у ожидания и без плана — нет', () => {
        expect(card(BOOKED)).toContain('По брони «Аренда».');
        expect(card(BOOKED)).toContain('отвязать');
        expect(card(FACT)).not.toContain('отвязать');
        expect(card({ ...FACT, parentEventId: null, parentPlanPriority: null })).not.toContain('отвязать');
        // Доход по брони «Получено»: отвязанный обратно подсказкой не привязать — считался бы дважды (ревью П3).
        expect(card({ ...BOOKED, type: 'INCOME' as const })).toContain('По брони «Аренда».');
        expect(card({ ...BOOKED, type: 'INCOME' as const })).not.toContain('отвязать');
    });
    it('привязка и отвязка — одной ручкой, без «удалить и записать заново» — сторож по исходнику', () => {
        const src = readFileSync(new URL('./EventCard.tsx', import.meta.url), 'utf8');
        expect(src).toContain('setFactBooking(e.id, null)');
        expect(src).toContain('setFactBooking(e.id, b.id)');
        expect(src).toContain('fetchBookingMatches(');
    });
});
