import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import { WhyPlate } from './WhyPlate';
import type { PocketResponse, UpcomingItem } from '../../types/api';

type Line = PocketResponse['breakdown'][number];
const line = (type: string, amount: number, details: string[] = []): Line =>
    ({ type: type as Line['type'], label: 'подпись бэка', amount, details });

const bron = (date: string, amount: number, description: string, overdue = true): UpcomingItem => ({
    id: `e-${date}-${description}`, date, categoryName: 'Обязательные платежи', amount, description,
    overdue, wishlist: false, priority: 'HIGH', type: 'EXPENSE',
});

/** Тестовый человек стенда 16.11 вкратце: сверка 29 авг., брони без отметки — с конца августа до ноября. */
function stand(over: Partial<PocketResponse> = {}): PocketResponse {
    return {
        pocket: 17_000, currentBalance: 48_800, buffer: 0, checkpointDate: '2026-08-29',
        horizon: { type: 'NEXT_INCOME', endDate: '2026-11-25', label: '', fallback: false },
        minPoint: { date: '2026-11-24', balance: 17_000, drivenBy: null },
        minPointWithForecast: null,
        breakdown: [
            line('STARTING_BALANCE', 48_800),
            line('OVERDUE_RESERVE', -10_000),
            line('PLANNED_EXPENSES', -21_800),
            line('TRAJECTORY_MIN', 17_000),
            line('POCKET', 17_000),
            line('CREDIT_RESTORE', -15_000),
        ],
        upcoming: [
            bron('2026-10-01', 4_000, 'Коммуналка'),
            bron('2026-08-31', 2_000, 'Стрижка'),
            bron('2026-11-10', 4_000, 'Продукты'),
            bron('2026-11-20', 21_800, 'Аренда', false),
        ],
        trajectory: [{ date: '2026-11-17', balance: 48_800, income: 0, expense: 0, balanceWithForecast: null, items: [] }],
        pocketWithDeposits: 47_000,
        ...over,
    } as unknown as PocketResponse;
}

const noop = { busy: () => false, onMark: () => {}, onSkip: () => {} };
const render = (p: PocketResponse, extra: Partial<Parameters<typeof WhyPlate>[0]> = {}) =>
    renderToStaticMarkup(<WhyPlate data={p} size="narrow" onNz={() => {}} onReanchor={() => {}} overdue={noop} {...extra} />)
        .replace(/\s/g, ' ');
const rows = (html: string) => [...html.matchAll(/data-row="([^"]+)"/g)].map(m => m[1]);

describe('WhyPlate — «Из чего число»', () => {
    it('на телефоне свёрнуто: заголовок и полоса из двух кусков, строк нет', () => {
        const html = render(stand());
        expect(html).toContain('aria-expanded="false"');
        expect(html).toContain('data-bar="go"');
        expect(html).toContain('data-bar="free"');
        expect(rows(html)).toEqual([]);
        expect(html).toContain('уйдёт по плану 31 800 ₽');
        expect(html).toContain('свободно 17 000 ₽');
    });

    it('раскрыто: строки по порядку, итог, «Кроме этого», НЗ — последней строкой', () => {
        const html = render(stand(), { initialOpen: true });
        expect(rows(html)).toEqual([
            'На картах', 'Брони с прошедшей датой', 'Ещё уйдёт до 24 ноября', 'Свободно',
            'Вернуть на кредитку', 'Если распечатать вклад',
        ]);
        expect(html.lastIndexOf('Задать НЗ')).toBeGreaterThan(html.lastIndexOf('data-row'));
        expect(html).toContain('НЗ не задан');
    });

    it('метки строк повторяют куски полосы: остаток — оба, вычеты — «уйдёт», итог — «свободно»', () => {
        const html = render(stand(), { initialOpen: true });
        const marks = [...html.matchAll(/data-row="([^"]+)".*?data-mark="([^"]+)"/g)].map(m => [m[1], m[2]]);
        expect(marks).toEqual([
            ['На картах', 'both'], ['Брони с прошедшей датой', 'go'], ['Ещё уйдёт до 24 ноября', 'go'], ['Свободно', 'free'],
        ]);
    });

    it('ANO-94: строка расходов и итог называют дату самого низкого остатка', () => {
        const html = render(stand(), { initialOpen: true });
        expect(html).toContain('Ещё уйдёт до 24 ноября');
        expect(html).toContain('самый низкий остаток — 24 ноября');
    });

    it('брони с прошедшей датой: пояснение — сколько и с какого по какое; список скрыт, пока строка не раскрыта', () => {
        const html = render(stand(), { initialOpen: true });
        expect(html).toContain('3 строки с 31 авг. по 10 нояб. — оплата не отмечена');
        expect(html).not.toContain('data-list="overdue"');
        expect(html).not.toContain('Отметить оплату');
    });

    it('раскрыт список: месяцы по порядку дат, у каждой брони — «Отметить оплату: сумма · дата», внизу — «Обновить»', () => {
        const html = render(stand(), { initialOpen: true, initialOverdueOpen: true });
        const list = html.slice(html.indexOf('data-list="overdue"'));
        const months = ['август', 'октябрь', 'ноябрь'].map(m => list.indexOf(`>${m}<`));
        expect(months.every(i => i > 0)).toBe(true);
        expect(months).toEqual([...months].sort((a, b) => a - b));
        expect([...list.matchAll(/aria-label="Отметить оплату: ([^"]+)"/g)].map(m => m[1])).toEqual([
            '2 000 ₽ · 31 авг.', '4 000 ₽ · 1 окт.', '4 000 ₽ · 10 нояб.',
        ]);
        expect(list).toContain('Всё это уже оплачено? Обнови остаток — брони до сверки снимутся разом.');
        expect(list).toContain('>Обновить<');
    });

    it('занятая бронь — кружок и «Не было» недоступны', () => {
        const busyOne = { busy: (id: string) => id === 'e-2026-08-31-Стрижка', onMark: () => {}, onSkip: () => {} };
        const html = render(stand(), { initialOpen: true, initialOverdueOpen: true, overdue: busyOne });
        for (const act of ['Отметить оплату', 'Не было']) {
            expect(html).toMatch(new RegExp(`disabled="" aria-label="${act}: 2 000 ₽ · 31 авг\\."|aria-label="${act}: 2 000 ₽ · 31 авг\\." disabled=""`));
            expect(html).not.toMatch(new RegExp(`aria-label="${act}: 4 000 ₽ · 1 окт\\." disabled=""`));
        }
    });

    it('у каждой брони с прошедшей датой — «Не было» (решение 73, п. 6)', () => {
        const html = render(stand(), { initialOpen: true, initialOverdueOpen: true });
        expect([...html.matchAll(/aria-label="Не было: ([^"]+)"/g)].map(m => m[1])).toEqual([
            '2 000 ₽ · 31 авг.', '4 000 ₽ · 1 окт.', '4 000 ₽ · 10 нояб.',
        ]);
    });

    it('нехватка: итог «Не хватает», метка — цветом нехватки, куска «свободно» нет', () => {
        const html = render(stand({ pocket: -1_600, minPoint: { date: '2026-11-24', balance: -1_600, drivenBy: null } }), { initialOpen: true });
        expect(html).toMatch(/data-row="Не хватает".*?data-mark="short"/);
        expect(html).not.toContain('data-bar="free"');
    });

    it('при нехватке показывает оговорку, если со вклада получится ровно ноль', () => {
        const shortage = { pocket: -1600, minPoint: { date: '2026-11-24', balance: -1600, drivenBy: null } };
        const html = render(stand({ ...shortage, pocketWithDeposits: 0 }), { initialOpen: true });
        expect(html).toMatch(/data-row="Если распечатать вклад".*?0 ₽/);
        expect(html).toContain('столько будет свободно, если снять вклад');
        const noDeposits = render(stand({ ...shortage, pocketWithDeposits: null }), { initialOpen: true });
        expect(rows(noDeposits)).not.toContain('Если распечатать вклад');
    });

    it('на 1440 раскрыто сразу, «Кроме этого» — своей колонкой', () => {
        const html = renderToStaticMarkup(<WhyPlate data={stand()} size="wide" onNz={() => {}} onReanchor={() => {}} overdue={noop} />);
        expect(html).toContain('aria-expanded="true"');
        expect(html).toContain('grid-cols-2');
        expect(html.indexOf('Кроме этого')).toBeGreaterThan(html.indexOf('Задать НЗ'));
    });
});

describe('WhyPlate — пояснения из справки под строками (спека среза 2, «Справка → подача»)', () => {
    /** Пояснение под строкой: текст между подписью строки и следующей строкой. */
    const noteOf = (html: string, label: string) => {
        const start = html.indexOf(`data-row="${label}"`);
        const end = html.indexOf('data-row=', start + 1);
        return html.slice(start, end < 0 ? undefined : end).replace(/<[^>]+>/g, ' ');
    };

    it('бронь без оплаты держится — под строкой броней с прошедшей датой, не под «Ещё уйдёт» (решение 73, п. 4)', () => {
        const withOverdue = render(stand(), { initialOpen: true });
        expect(noteOf(withOverdue, 'Брони с прошедшей датой'))
            .toContain('3 строки с 31 авг. по 10 нояб. — оплата не отмечена; бронь без оплаты держится');
        expect(noteOf(withOverdue, 'Ещё уйдёт до 24 ноября')).not.toContain('держится');
        expect(withOverdue.split('держится').length - 1, 'только под строкой броней').toBe(1);

        const none = stand({
            breakdown: [line('STARTING_BALANCE', 48_800), line('PLANNED_EXPENSES', -21_800),
                line('TRAJECTORY_MIN', 27_000), line('POCKET', 27_000)],
            upcoming: [bron('2026-11-20', 21_800, 'Аренда', false)],
        });
        expect(noteOf(render(none, { initialOpen: true }), 'Ещё уйдёт до 24 ноября')).not.toContain('держится');
    });

    it('сначала взнос, остальное твоё — под строкой взносов, с именами копилок и без них', () => {
        const contrib = (details: string[]) => stand({
            breakdown: [line('STARTING_BALANCE', 48_800), line('SAVINGS_CONTRIBUTIONS', -5_000, details),
                line('TRAJECTORY_MIN', 43_800), line('POCKET', 43_800)],
            upcoming: [],
        });
        expect(noteOf(render(contrib(['Отпуск']), { initialOpen: true }), 'Взносы в копилки'))
            .toContain('Отпуск; сначала взнос, остальное твоё');
        expect(noteOf(render(contrib([]), { initialOpen: true }), 'Взносы в копилки'))
            .toContain('сначала взнос, остальное твоё');
    });
});

describe('WhyPlate — две настоящие даты (выбранный срок и день минимума)', () => {
    it('свёрнуто — блока двух дат нет; раскрыто — показывает обе даты и не подставляет конец срока к суммам до минимума', () => {
        const collapsed = render(stand());
        expect(collapsed).not.toContain('data-breakdown-dates');

        const months3 = stand({
            horizon: { type: 'MONTHS', endDate: '2027-02-17', label: '3 мес (до 17.02)', fallback: false },
            minPoint: { date: '2026-11-24', balance: 17_000, drivenBy: null },
            breakdown: [
                line('STARTING_BALANCE', 48_800),
                line('PLANNED_EXPENSES', -41_800),
                line('PLANNED_INCOME', 10_000),
                line('TRAJECTORY_MIN', 17_000),
                line('POCKET', 17_000),
            ],
        });
        const html = render(months3, { initialOpen: true });
        expect(html).not.toContain('data-breakdown-horizon');
        expect(html).toContain('Самый низкий остаток — 24 нояб.');
        expect(html).toContain('Расходы и доходы ниже — до этого дня; дальше по плану не ниже.');
        // Суммы до минимума обязаны держать дату минимума (24 ноября), а не дату конца срока (17 февраля).
        expect(html).toContain('data-row="Ещё уйдёт до 24 ноября"');
        expect(html).toContain('data-row="Придёт до 24 ноября"');
        expect(html).not.toContain('Ещё уйдёт до 17 февраля');
        expect(html).not.toContain('Придёт до 17 февраля');
    });

    it('при отсутствии второго дохода, минимуме сегодня, НЗ и нехватке поясняет обе даты честно', () => {
        const noSecondTodayGap = stand({
            pocket: -6_600,
            buffer: 5_000,
            horizon: { type: 'SECOND_INCOME', endDate: '2026-12-17', label: 'до 17.12 (второй доход не найден)', fallback: true },
            minPoint: { date: '2026-11-17', balance: -1_600, drivenBy: null },
            breakdown: [
                line('STARTING_BALANCE', 8_400),
                line('OVERDUE_RESERVE', -10_000),
                line('TRAJECTORY_MIN', -1_600),
                line('BUFFER', -5_000),
                line('POCKET', -6_600),
            ],
        });
        const html = render(noSecondTodayGap, { initialOpen: true });
        expect(html).toContain('Срок — до 17.12 (второй доход не найден)');
        expect(html).toContain('Самый низкий остаток — сегодня, 17 нояб.');
        expect(html).toContain('Расходы и доходы ниже — на сегодня; дальше по плану не ниже.');
    });
});
