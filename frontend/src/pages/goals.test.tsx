/**
 * «Цели» среза 4 (пп. 19–20; доски S4-G1–S4-G3): НЗ первой — на основной карте и на своём счёте; лист НЗ в обоих «Где
 * лежит»; карточка копилки на своём счёте; «Где будут лежать деньги» у новой цели. Листы — Radix Dialog на портале, на
 * сервере они не рисуются: FormSheet подменён простым div. Нажатия проверяет стенд; куда ведут кнопки — исходник.
 */
import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { ReactNode } from 'react';
import type { Account, PocketResponse, TargetFund } from '../types/api';
import { fmtNum, fmtRub } from '../lib/format';
import { NZ_MEANING } from '../lib/help';
import { NZ_ON_ACCOUNT_NOTE, NZ_WHERE_NOTE } from '../lib/reserve';
import { WHERE_MAIN_SUB, WHERE_OWN_SUB } from '../lib/fundAccount';

vi.mock('../components/FormSheet', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
const Plain = ({ children }: { children?: ReactNode }) => <div>{children}</div>;
vi.mock('../components/ui/sheet', () => ({ Sheet: Plain, SheetContent: Plain, SheetHeader: Plain, SheetTitle: Plain, SheetDescription: Plain }));
const { ReserveCard, FundCard, WithdrawSheet, FundWhere, CreateFundModal, EditFundModal, GoalsHint, GoalsExample } = await import('./Funds');
const { NzForm } = await import('../components/pocket/NzSheet');

// Пробелы схлопываются, кроме неразрывного: им fmtRub отделяет разряды и ₽.
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/[ \t\r\n]+/g, ' ');
const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
/** Радиокнопка выбора со значением `value` отмечена. */
const checked = (html: string, value: string) => (html.match(new RegExp(`<input[^>]*value="${value}"[^>]*>`))?.[0] ?? '').includes('checked');

const fund = (over: Partial<TargetFund>): TargetFund => ({
    id: 'otpusk', name: 'Отпуск', targetAmount: 64_000, currentBalance: 30_000, accountId: null, status: 'FUNDING', priority: 1,
    targetDate: null, estimatedCompletionDate: null, purchaseType: 'SAVINGS', creditRate: null, creditTermMonths: null,
    wishlistStatus: null, reserve: false, ...over,
});
const account = (over: Partial<Account>): Account => ({
    id: 'dep', name: 'Вклад', kind: 'DEPOSIT', trackBalance: true, purposeCategoryId: null, purposeCategoryName: null,
    creditLimit: null, availableFloor: null, isDefault: false, sortOrder: 1, balance: 60_000, balanceDate: '2026-11-01',
    debt: null, allocatedThisMonth: null, floorSuggestion: null, ...over,
});
const main = account({ id: 'main', name: 'Основная', kind: 'DEBIT', isDefault: true });
const dep = account({});
const sav = account({ id: 'sav', name: 'Накопительный' });
const nzCard = fund({ id: 'nz', name: 'НЗ', reserve: true, targetAmount: 30_000, currentBalance: 0, priority: 0 });
const nzDep = { ...nzCard, accountId: 'dep', currentBalance: 60_000 };
const otpuskSav = fund({ accountId: 'sav' });
const pocket = { pocket: 17_000, buffer: 30_000, horizon: { endDate: '2026-12-05' } } as PocketResponse;
const noop = () => {};

describe('карточка НЗ — первой в «Целях» (п. 19; S4-G1, S4-G2)', () => {
    it('на основной карте: «сколько держать», что это значит для «Свободно», «Изменить» и «Перенести на свой счёт»', () => {
        const t = text(renderToStaticMarkup(<ReserveCard nz={nzCard} account={undefined} onSheet={noop} onSave={noop} onWithdraw={noop} />));
        expect(t).toContain(`НЗ — запас ${fmtNum(30_000)} ₽`);
        expect(t).toContain('лежит на основной карте');
        expect(t).toContain(`«Свободно» считается так, чтобы на карте оставалось не меньше ${fmtRub(30_000)}. Свой счёт для запаса проще`);
        expect(t).toContain('Изменить');
        expect(t).toContain('Перенести на свой счёт');
        expect(t).not.toContain('Отложить');
    });

    it('на своём счёте: остаток счёта, где лежит и когда обновлён; «Отложить», «Обновить остаток», карандаш — лист НЗ', () => {
        const html = renderToStaticMarkup(<ReserveCard nz={nzDep} account={dep} onSheet={noop} onSave={noop} onWithdraw={noop} />);
        const t = text(html);
        expect(t).toContain(`НЗ — запас ${fmtNum(60_000)} ₽`);
        expect(t).toContain('лежит на «Вклад» · обновлён 1 нояб.');
        expect(t).toContain(NZ_ON_ACCOUNT_NOTE);
        expect(t).toContain('Отложить');
        expect(t).toContain('Обновить остаток');
        expect(html).toContain('aria-label="Изменить НЗ"');
        expect(t).not.toContain('Перенести на свой счёт');
    });
});

describe('цель на своём счёте (п. 20; S4-G1)', () => {
    it('где лежит и когда обновлён; «Отложить» и «Обновить остаток»; прежнего запрета перевода нет', () => {
        const t = text(renderToStaticMarkup(<FundCard fund={otpuskSav} account={sav} plan={null} mainId="main" onTransfer={noop} onSave={noop} onEdit={noop} onContribute={noop} onWithdraw={noop} />));
        expect(t).toContain('лежит на «Накопительный» · обновлён 1 нояб.');
        expect(t).toContain('Отложить');
        expect(t).toContain('Обновить остаток');
        expect(t).not.toContain('Пополнять переводом нельзя');
    });

    it('цель достигнута — «Отложить» нет, остаток обновить можно', () => {
        const t = text(renderToStaticMarkup(
            <FundCard fund={{ ...otpuskSav, status: 'REACHED' }} account={sav} plan={null} mainId="main" onTransfer={noop} onSave={noop} onEdit={noop} onContribute={noop} onWithdraw={noop} />));
        expect(t).not.toContain('Отложить');
        expect(t).toContain('Обновить остаток');
    });

    it('цель без счёта: «Отложить» — лист суммы, «Обновить остаток» нет; лежит на основной карте', () => {
        const t = text(renderToStaticMarkup(<FundCard fund={fund({})} account={undefined} plan={null} mainId="main" onTransfer={noop} onSave={noop} onEdit={noop} onContribute={noop} onWithdraw={noop} />));
        expect(t).toContain('Отложить');
        expect(t).toContain('лежит на основной карте');
        expect(t).not.toContain('Обновить остаток');
        expect(read('./Funds.tsx')).toContain('onClick={() => (fund.accountId ? onSave(fund) : onTransfer(fund))}>Отложить');
    });

    it('«Отложить» — форма «+» с этой копилкой: там строка «на картах станет на … меньше» (S4-G4)', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain("<QuickAddModal preset={{ type: 'FUND_TRANSFER', targetFundId: saveTo.id }}");
        expect(page).toContain('onSheet={toAccount => setNzSheet({ toAccount })} onSave={setSaveTo} onWithdraw={setWithdrawFund} />');
        expect(read('../components/Fab.tsx')).toContain('fund: fund && { name: fund.name, account: fundAccount },');
    });
});

describe('новая цель: «Где будут лежать деньги» (п. 20; S4-G3)', () => {
    const where = (w: 'account' | 'main') => renderToStaticMarkup(
        <FundWhere where={w} onWhere={noop} accountId="dep" onAccount={noop} onAdd={noop}
            choices={[{ id: 'dep', label: 'Вклад', taken: false }, { id: 'sav', label: 'Накопительный — здесь цель «Отпуск»', taken: true }]} />);

    it('свой счёт — советуем, цена каждого ответа — одной строкой; выбран свой счёт', () => {
        const html = where('account');
        const t = text(html);
        expect(t).toContain('Где будут лежать деньги');
        expect(t).toContain(`На своём счёте — советуем ${WHERE_OWN_SUB}`);
        expect(t).toContain(`На основной карте ${WHERE_MAIN_SUB}`);
        expect(html).toMatch(/<input type="radio" name="fund-where"[^>]*checked/);
    });

    it('счета: свободный — выбором, занятый другой копилкой — виден, но недоступен; «Новый счёт» — здесь же', () => {
        const html = where('account');
        expect(checked(html, 'dep')).toBe(true);
        expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Накопительный — здесь цель «Отпуск»<\/button>/);
        expect(text(html)).toContain('Новый счёт');
    });

    it('на основной карте — выбора счёта нет', () => {
        expect(text(where('main'))).not.toContain('Новый счёт');
    });

    it('лист новой цели: свой счёт — по умолчанию, выбран первый свободный, основной в выборе нет', () => {
        const html = renderToStaticMarkup(<CreateFundModal accounts={[main, sav, dep]} funds={[nzCard, otpuskSav]}
            onClose={noop} onSuccess={noop} onAccountAdded={noop} />);
        expect(html).toMatch(/<input type="radio" name="fund-where"[^>]*checked=""[^>]*>[\s\S]*?На своём счёте/);
        expect(checked(html, 'dep')).toBe(true);
        expect(html).not.toContain('value="main"');
        expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Накопительный — здесь цель «Отпуск»<\/button>/);
    });

    it('свободного счёта нет — ни один не выбран, «Новый счёт» рядом', () => {
        const html = renderToStaticMarkup(<CreateFundModal accounts={[main, sav]} funds={[nzCard, otpuskSav]}
            onClose={noop} onSuccess={noop} onAccountAdded={noop} />);
        expect(html).not.toMatch(/<input[^>]*name="fund-account"[^>]*checked/);
        expect(text(html)).toContain('Новый счёт');
    });

    it('заведённый здесь счёт выбран сразу — и у новой цели, и у НЗ', () => {
        expect(read('./Funds.tsx')).toContain('onAdded={(a) => { setAdding(false); onAccountAdded(a); setAccountId(a.id); }} />');
        expect(read('../components/pocket/NzSheet.tsx')).toContain('onAdded={(a) => { setAdding(false); onAccountAdded(a); setAccountId(a.id); }} />');
    });

    it('счёт уходит только с ответом «На своём счёте»; без счёта цель не создать', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain("const placeId = where === 'account' ? accountId || null : null;");
        expect(page).toContain('accountId: placeId,');
        expect(page).toContain("disabled={loading || !name.trim() || (where === 'account' && !accountId)}>");
    });
});

describe('лист НЗ (п. 19; S4-G2) — оба «Где лежит»', () => {
    const form = (nz: TargetFund, toAccount = false) => renderToStaticMarkup(
        <NzForm nz={nz} funds={[nz, otpuskSav]} accounts={[main, dep, sav]} pocket={pocket} toAccount={toAccount}
            onClose={noop} onSaved={noop} onAccountAdded={noop} />);

    it('на основной карте: «Сколько держать», что это значит и «Свободно» сейчас за вычетом НЗ', () => {
        const html = form(nzCard);
        const t = text(html);
        expect(t).toContain(NZ_MEANING);
        expect(html).toContain('aria-label="Сколько держать"');
        expect(html).toContain('value="30000"');
        expect(checked(html, 'card')).toBe(true);
        expect(t).toContain(NZ_WHERE_NOTE);
        expect(t).toContain(`«Свободно до 5 дек.» — ${fmtRub(17_000)}: уже за вычетом ${fmtRub(30_000)} НЗ.`);
        expect(t).not.toContain('Новый счёт');
    });

    it('на своём счёте: счета без основной, занятый — недоступен, «Новый счёт»; «Сколько держать» нет', () => {
        const html = form(nzDep);
        const t = text(html);
        expect(checked(html, 'account')).toBe(true);
        expect(checked(html, 'dep')).toBe(true);
        expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Накопительный — здесь цель «Отпуск»<\/button>/);
        expect(t).toContain('Новый счёт');
        expect(html).not.toContain('value="main"');
        expect(html).not.toContain('aria-label="Сколько держать"');
        expect(t).not.toContain('«Свободно до');
    });

    it('«Перенести на свой счёт» открывает лист сразу на своём счёте; без выбранного счёта не сохранить', () => {
        const html = form(nzCard, true);
        expect(checked(html, 'account')).toBe(true);
        expect(html).not.toContain('aria-label="Сколько держать"');
        expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Сохранить<\/button>/);
        expect(form(nzCard)).not.toMatch(/<button[^>]*disabled=""[^>]*>Сохранить<\/button>/);
    });

    it('на основной счёт не уходит; нечитаемую сумму не сохранить', () => {
        const src = read('../components/pocket/NzSheet.tsx');
        expect(src).toContain('reserveDto(nz, { accountId: onAccount ? accountId : null, keep: amount ?? 0 })');
        expect(src).toContain('(onAccount ? accountId != null : amount == null || Number.isFinite(amount));');
    });

    it('лист открывают оба места: «почему столько» на «Сегодня» и карточка НЗ в «Целях»', () => {
        expect(read('./Today.tsx')).toContain("<NzSheet open={sheet === 'nz'}");
        const page = read('./Funds.tsx');
        expect(page).toContain('<NzSheet open={nzSheet != null} toAccount={nzSheet?.toAccount}');
        // НЗ — первой карточкой; «Перенести на свой счёт» открывает лист сразу на своём счёте.
        expect(page).toMatch(/\{nz && \(\s+<ReserveCard nz=\{nz\}/);
        expect(page).toContain('onClick={() => onSheet(true)}>Перенести на свой счёт');
    });
});

// ── Срез 6 «Цели» (пп. 6–9; S6-G1, S6-G2, S6-G3, S6-X1) ─────────────────────────────────────────────

const card = (f: TargetFund, plan: Parameters<typeof FundCard>[0]['plan']) => renderToStaticMarkup(
    <FundCard fund={f} account={sav} plan={plan} mainId="main" onTransfer={noop} onSave={noop} onEdit={noop} onContribute={noop} onWithdraw={noop} />);
const goal = fund({ accountId: 'sav', currentBalance: 16_000, targetDate: '2027-07-01' });

describe('карточка цели (срез 6, Ц11–Ц18; S6-G1)', () => {
    it('«16 000 ₽ из 64 000», полоса длиной доли, «Накоплено» и процента цифрой нет', () => {
        const html = card(goal, null);
        expect(text(html)).toContain(`Отпуск 16 000 ₽ из ${fmtNum(64_000)}`.replace('16 000', fmtNum(16_000)));
        expect(html).toContain('style="width:25%"');
        expect(text(html)).not.toContain('Накоплено');
        expect(text(html)).not.toContain('25%');
    });

    it('со взносами: строка взносов акцентом, следующий взнос; «Поставить взносы» нет', () => {
        const t = text(card(goal, { monthly: 6_000, day: 25, next: '2026-12-25', onIncomeDay: true })).replace(/ /g, ' ');
        expect(t).toContain('по 6 000 ₽ в месяц, 25-го — до 1 июля');
        expect(t).toContain('следующий взнос — 25 дек., в день зарплаты; стоит в плане');
        expect(t).not.toContain('Поставить взносы');
    });

    it('без взносов: «взносов в плане нет · в нынешнем темпе — к …» и «Поставить взносы»', () => {
        const t = text(card({ ...goal, estimatedCompletionDate: '2028-03-01' }, null));
        expect(t).toContain('до 1 июля · взносов в плане нет · в нынешнем темпе — к марту 2028');
        expect(t).toContain('Поставить взносы');
    });

    it('на основной карте — «Поставить взносы» нет: бэк туда переводов не ставит', () => {
        expect(text(card({ ...goal, accountId: 'main' }, null))).not.toContain('Поставить взносы');
        expect(read('./Funds.tsx')).toContain('mainId={accounts.find(a => a.isDefault)?.id ?? null}');
    });

    it('журнал не прочитан — о взносах карточка молчит', () => {
        const t = text(card(goal, undefined));
        expect(t).not.toContain('взнос');
        expect(t).not.toContain('Поставить взносы');
    });

    it('вне плана — бледнее, пометка «Примерить покупку»; карандаш и «Отложить» на месте', () => {
        const html = card({ ...goal, wishlistStatus: 'OPEN' }, null);
        expect(html).toContain('opacity-[.72]');
        expect(text(html)).toContain('копишь из «Примерить покупку» — пока обсуждается, вне плана');
        expect(html).toContain('aria-label="Изменить цель"');
        expect(text(html)).toContain('Отложить');
        expect(text(html)).not.toContain('Поставить взносы');
    });

    it('достигнута — «Цель достигнута», «Отложить» нет', () => {
        const t = text(card({ ...goal, status: 'REACHED' }, null));
        expect(t).toContain('Цель достигнута');
        expect(t).not.toContain('Отложить');
    });

    it('без суммы цели — одна сумма, без полосы и без строки о взносах; срок виден', () => {
        const html = card({ ...goal, targetAmount: null }, null);
        expect(html).not.toContain('style="width:');
        expect(text(html)).not.toContain(' из ');
        expect(text(html)).not.toContain('взнос');
        expect(text(html)).toContain('до 1 июля');
    });

    it('«Поставить взносы» у цели без срока открывает правку с включёнными взносами; со сроком — лист взносов', () => {
        expect(read('./Funds.tsx'))
            .toContain('onContribute={f => (f.targetDate ? setContributeFund(f) : setEdit({ fund: f, contributions: true }))}');
        // Вписал срок и сохранил — взносы встали: выключатель включён с открытия, уходит contributions: true.
        const html = renderToStaticMarkup(<EditFundModal fund={goal} plan={null} startContributions accounts={[main, sav]}
            funds={[goal]} onClose={noop} onSuccess={noop} />);
        expect(html).toMatch(/role="switch"[^>]*checked/);
    });
});

describe('список «Целей» (срез 6, п. 6; S6-G1, S6-X1)', () => {
    const page = read('./Funds.tsx');

    it('карточки «Свободно» и свёртки «Копилки» нет; порядок — goalOrder; «Новая цель» — под списком', () => {
        expect(page).not.toMatch(/PocketCard|showFunds|Копилки/);
        expect(page).toContain('{goalOrder(goals).map(fund => (');
        expect(page.indexOf('{goalOrder(goals).map(')).toBeLessThan(page.indexOf('<NewGoal onClick='));
    });

    it('1440: две колонки, НЗ — первой; «Новая цель» — под ними, не шире колонки', () => {
        expect(page).toContain('lg:grid lg:grid-cols-2');
        expect(page.indexOf('<ReserveCard nz={nz}')).toBeLessThan(page.indexOf('{goalOrder(goals).map('));
        expect(page).toContain('lg:max-w-[560px]');
    });

    it('слова экрана — «цель»: ни «фонд», ни «копилка» на экране', () => {
        const visible = page.replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '').match(/>[^<>{}]*</g)?.join(' ') ?? '';
        expect(visible).not.toMatch(/фонд|копилк/i);
        expect(page).not.toMatch(/'[^']*(фонд|копилк)[^']*'/i);
    });
});

describe('лист новой цели (срез 6, п. 7; S6-G2)', () => {
    const html = renderToStaticMarkup(<CreateFundModal accounts={[main, sav, dep]} funds={[nzCard]}
        onClose={noop} onSuccess={noop} onAccountAdded={noop} />);
    const t = text(html);

    it('срок чипами «полгода · год · к дате · без срока»', () => {
        for (const v of ['half', 'year', 'date', 'none']) expect(html).toMatch(new RegExp(`name="goal-term"[^>]*value="${v}"`));
        expect(t).toMatch(/полгода .*год .*к дате .*без срока/);
    });

    it('«Ставить взносы в план» — выключатель; без суммы и срока не нажимается и молчит', () => {
        expect(t).toContain('Ставить взносы в план');
        expect(html).toMatch(/<input type="checkbox" role="switch"[^>]*disabled=""/);
        expect(t).not.toContain('не посчитать');
    });

    it('типа «Кредит» нет — строка «Покупка в кредит — в «Примерить покупку»»; кнопка «Создать цель»', () => {
        expect(t).not.toContain('Тип покупки');
        expect(t).toContain('Покупка в кредит — в «Примерить покупку».');
        expect(t).toContain('Создать цель');
        expect(read('./Funds.tsx')).toContain("purchaseType: 'SAVINGS',");
    });

    it('строка взносов — с бэка, строка о «Свободно» — по ней и по концам «до дохода» и «2-й доход»', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain('const preview = usePreview(contributions ? { amount: amount!, targetDate, accountId: placeId } : null);');
        expect(page).toContain("const free = contributions && preview && preview !== 'failed' && ends.next ? freeLine(preview, ends.next, ends.second) : null;");
        expect(page).toContain("fetchPocket('SECOND_INCOME')");
        expect(page).toMatch(/createFund\(\{[\s\S]{0,300}contributions,\s*\}\)/);
    });

    it('ответ на прошлые сумму и срок не применяется', () => {
        expect(read('./Funds.tsx')).toContain('.then(r => { if (seq.current === n) setC(r); })');
    });
});

describe('правка цели (срез 6, п. 8; Ц19, Ц20)', () => {
    const edit = (f: TargetFund, plan: Parameters<typeof EditFundModal>[0]['plan'] = null) => text(renderToStaticMarkup(
        <EditFundModal fund={f} plan={plan} accounts={[main, sav]} funds={[f]} onClose={noop} onSuccess={noop} />));

    it('у накопления — «Ставить взносы в план», типа и ставки нет; «Удалить цель»', () => {
        const t = edit(goal, { monthly: 6_000, day: 25, next: '2026-12-25', onIncomeDay: true });
        expect(t).toContain('Изменить цель');
        expect(t).toContain('Ставить взносы в план');
        expect(t).not.toContain('Тип покупки');
        expect(t).toContain('Удалить цель');
    });

    it('у кредита, заведённого раньше, — тип и ставка, взносов нет', () => {
        const t = edit({ ...goal, purchaseType: 'CREDIT', creditRate: 18, creditTermMonths: 12 });
        expect(t).toContain('Тип покупки');
        expect(t).not.toContain('Ставить взносы в план');
    });

    it('без срока — выключатель не нажимается: «Без срока взносы не посчитать.»', () => {
        expect(edit({ ...goal, targetDate: null })).toContain('Без срока взносы не посчитать.');
    });

    it('на основной карте — выключатель не нажимается: бэк взносы туда не ставит', () => {
        expect(edit({ ...goal, accountId: 'main' })).toContain('На основной карте взносы не ставятся');
        expect(edit(goal)).not.toContain('На основной карте взносы не ставятся');
    });

    it('журнал не прочитан — выключателя нет: не врать «взносов нет», когда они, может, стоят', () => {
        expect(text(renderToStaticMarkup(<EditFundModal fund={goal} plan={undefined} accounts={[main, sav]} funds={[goal]}
            onClose={noop} onSuccess={noop} />))).not.toContain('Ставить взносы в план');
        const html = renderToStaticMarkup(<EditFundModal fund={goal} plan={null} accounts={[main, sav]} funds={[goal]} onClose={noop} onSuccess={noop} />);
        expect(html).not.toMatch(/role="switch"[^>]*checked/);
    });

    it('не трогали выключатель — null: взносы вперёд пересчитывает бэк; выключили — false', () => {
        expect(read('./Funds.tsx')).toContain('contributions: contributions !== (plan != null) ? contributions : null,');
    });
});

describe('«Цели» у нового человека (срез 6, п. 9; S6-G3)', () => {
    it('подсказка: «После плана …», «Завести цель», «Не сейчас», «Скрыть все подсказки»', () => {
        const t = text(renderToStaticMarkup(<GoalsHint text="После плана до 25 нояб. остаётся 17 000 ₽" onCreate={noop} onClose={noop} onHideAll={noop} />));
        expect(t).toContain('После плана до 25 нояб. остаётся 17 000 ₽');
        expect(t).toContain('selfin сам поставит взносы в план');
        expect(t).toContain('Завести цель');
        expect(t).toContain('Не сейчас');
        expect(t).toContain('Скрыть все подсказки');
    });

    it('подсказка — только пока целей нет и ключом hints; пример — пока целей нет', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain('firstGoals(goals.length === 0, hints)');
        expect(page).toContain("onClose={() => changeHints(closeHint(hints, 'goals'))}");
        expect(page).toContain('{goals.length === 0 && <GoalsExample />}');
        expect(text(renderToStaticMarkup(<GoalsExample />))).toContain('Отпуск , 64 000 к 1 июля → по 8 000 в месяц, 25-го.');
    });

    it('НЗ с нулём — что это и «Задать НЗ»', () => {
        const t = text(renderToStaticMarkup(<ReserveCard nz={{ ...nzCard, targetAmount: 0 }} account={undefined} onSheet={noop} onSave={noop} onWithdraw={noop} />));
        expect(t).toContain(`НЗ — запас 0 ₽`);
        expect(t).toContain(NZ_MEANING);
        expect(t).toContain('Задать НЗ');
    });
});

describe('правка цели: строка взносов не расходится с карточкой (стенд 05.12)', () => {
    const edit = (f: TargetFund) => text(renderToStaticMarkup(<EditFundModal fund={f} accounts={[main, sav]} funds={[f]}
        plan={{ monthly: 6_000, day: 25, next: '2026-12-25', onIncomeDay: true }} onClose={noop} onSuccess={noop} />)).replace(/ /g, ' ');

    it('сумму и срок не трогали — строка стоящих взносов, как на карточке, а не пересчёт', () => {
        const t = edit(goal);
        expect(t).toContain('По 6 000 ₽ в месяц, 25-го — до 1 июля.');
        expect(t).not.toContain('Считаю взносы');
    });

    it('пересчёт с бэка — только когда сумма, срок или счёт другие или взносов не было; сменили счёт — по новому', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain("targetDate === (fund.targetDate ?? '') && !accountChanged");
        expect(page).toContain('? accountChanged ? { amount: amount!, targetDate, accountId: accountId || null } : { amount: amount!, targetDate, fundId: fund.id }');
    });

    it('предпросмотр не посчитался — так и говорит, а не «Считаю взносы…» навсегда', () => {
        expect(read('./Funds.tsx')).toContain(".catch(() => { if (seq.current === n) setC('failed'); });");
    });

    it('выбор счёта: без своего счёта — «Без своего счёта», не путается с «Основная карта»', () => {
        expect(read('./Funds.tsx')).toContain('<SelectItem value="NONE">Без своего счёта</SelectItem>');
    });
});

describe('«Цели» на 1440 — во всю ширину полосы (S6-X1)', () => {
    it('узкой колонки max-w-2xl у «Целей» нет: экран раскладывается сам', () => {
        expect(read('../App.tsx')).toMatch(/\[[^\]]*'\/funds'[^\]]*\]\.includes\(path\) \? undefined : 'max-w-2xl mx-auto'/);
    });
});

describe('«Снять» из копилки (хвост спринта 9)', () => {
    const fc = (f: TargetFund) => text(renderToStaticMarkup(
        <FundCard fund={f} account={sav} plan={null} mainId="main" onTransfer={noop} onSave={noop} onEdit={noop} onContribute={noop} onWithdraw={noop} />));

    it('у цели с деньгами — на своём счёте и без счёта, и у достигнутой', () => {
        expect(fc(otpuskSav)).toContain('Снять');
        expect(fc(fund({}))).toContain('Снять');
        expect(fc({ ...otpuskSav, status: 'REACHED' })).toContain('Снять');
    });

    it('нет: пустая копилка, цель на основной карте', () => {
        expect(fc({ ...otpuskSav, currentBalance: 0 })).not.toContain('Снять');
        expect(fc({ ...otpuskSav, accountId: 'main' })).not.toContain('Снять');
    });

    it('НЗ: на своём счёте — «Снять», пустое или на основной — нет: там уровень, а не деньги', () => {
        expect(text(renderToStaticMarkup(<ReserveCard nz={nzDep} account={dep} onSheet={noop} onSave={noop} onWithdraw={noop} />))).toContain('Снять');
        expect(text(renderToStaticMarkup(<ReserveCard nz={{ ...nzCard, targetAmount: 30_000 }} account={undefined} onSheet={noop} onSave={noop} onWithdraw={noop} />))).not.toContain('Снять');
        expect(text(renderToStaticMarkup(<ReserveCard nz={{ ...nzDep, currentBalance: 0 }} account={dep} onSheet={noop} onSave={noop} onWithdraw={noop} />))).not.toContain('Снять');
    });

    it('лист: сколько отложено и куда вернутся деньги — на карту со своего счёта, в свободные без счёта', () => {
        const onAcc = text(renderToStaticMarkup(<WithdrawSheet fund={otpuskSav} onClose={noop} onSuccess={noop} />));
        expect(onAcc).toContain(`Отпуск · отложено ${fmtRub(30_000)}`);
        expect(onAcc).toContain('Деньги вернутся на основную карту.');
        expect(text(renderToStaticMarkup(<WithdrawSheet fund={fund({})} onClose={noop} onSuccess={noop} />))).toContain('Деньги снова станут свободными.');
    });

    it('снимает отрицательным переводом, больше накопленного кнопка ждёт; после — перечитывает цели и счета', () => {
        const page = read('./Funds.tsx');
        expect(page).toContain('await transferToFund(attempts, fund.id, -num);');
        expect(page).toContain('const over = num != null && num > holds;');
        expect(page).toContain('onSuccess={() => { setWithdrawFund(null); load(); loadAccounts(); }}');
    });
});
