import { describe, expect, it } from 'vitest';
import { fmtRub as fmtC } from './format';
import { buildGapMode, type GapMode } from './gapMode';
import type { PocketResponse, UpcomingItem } from '../types/api';

type Row = Partial<UpcomingItem> & Pick<UpcomingItem, 'date' | 'amount'>;
const row = (r: Row): UpcomingItem => ({
    id: 'id-' + r.date + '-' + r.amount, categoryName: null, description: null,
    overdue: false, wishlist: false, priority: 'MEDIUM', type: 'EXPENSE', ...r,
});

/**
 * Случай владельца 24.09.2026: на счёте уже −2 685, сегодня «Досуг» на 1 000 — узкий день
 * сегодня, −3 685. Доход 28.09 выводит в 63 315.
 */
function owner(overrides: Partial<PocketResponse> = {}): PocketResponse {
    return {
        pocket: -3685,
        currentBalance: -2685,
        buffer: 0,
        checkpointDate: '2026-09-01',
        horizon: { type: 'NEXT_INCOME', endDate: '2026-09-28', label: 'до дохода 28.09', fallback: false },
        minPoint: { date: '2026-09-24', balance: -3685, drivenBy: null },
        minPointWithForecast: null,
        breakdown: [],
        trajectory: [
            { date: '2026-09-24', balance: -3685, income: 0, expense: 1000, balanceWithForecast: null, items: [] },
            { date: '2026-09-25', balance: -3685, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-26', balance: -3685, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-27', balance: -3685, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-28', balance: 63315, income: 75000, expense: 8000, balanceWithForecast: null, items: [] },
        ],
        wishlistCandidates: [],
        upcoming: [
            row({ date: '2026-09-24', amount: 1000, categoryName: 'Досуг' }),
            row({ date: '2026-09-28', amount: 8000, categoryName: 'Продукты' }),
        ],
        pocketAfterCreditRestore: -77205,
        pocketWithDeposits: null,
        pocketWithForecast: null,
        planHasExpectations: true,
        ...overrides,
    };
}

/**
 * НЗ задет (ANO-92): НЗ 5 000, сегодня «Досуг» на 1 000 — на счёте остаётся 3 000. Денег хватает,
 * но меньше НЗ на 2 000. Доход 28.09 выводит в 70 000.
 */
function nz(overrides: Partial<PocketResponse> = {}): PocketResponse {
    return owner({
        pocket: -2000,
        currentBalance: 4000,
        buffer: 5000,
        minPoint: { date: '2026-09-24', balance: 3000, drivenBy: null },
        trajectory: [
            { date: '2026-09-24', balance: 3000, income: 0, expense: 1000, balanceWithForecast: null, items: [] },
            { date: '2026-09-25', balance: 3000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-26', balance: 3000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-27', balance: 3000, income: 0, expense: 0, balanceWithForecast: null, items: [] },
            { date: '2026-09-28', balance: 70000, income: 75000, expense: 8000, balanceWithForecast: null, items: [] },
        ],
        pocketAfterCreditRestore: null,
        ...overrides,
    });
}

/** «Можно сдвинуть» текстом, как их видят «Цели»: объект несёт ещё и саму строку для «Сдвинуть». */
const asText = (g: GapMode | null) => g && { ...g, movable: g.movable.map(m => m.text) };

describe('buildGapMode (ANO-100)', () => {
    it('случай владельца: сегодня не хватает, доход закроет, «Досуг» можно сдвинуть', () => {
        expect(asText(buildGapMode(owner()))).toEqual({
            horizonLabel: 'до дохода 28.09',
            headline: `Сегодня по плану не хватает ${fmtC(3685)}`,
            lead: 'Сегодня по плану не хватает',
            shortfall: 3685,
            subline: `Доход 28.09 закроет разрыв, останется ${fmtC(63315)}.`,
            moveHeader: 'Можно сдвинуть на после 28.09:',
            movable: [`Досуг · 24.09 — ${fmtC(1000)} → не хватит ${fmtC(2685)}`],
        });
    });

    it('у строки «Можно сдвинуть» — сама строка плана, имя и исход: «Сдвинуть» на «Сегодня» переносит её', () => {
        const [row] = buildGapMode(owner())!.movable;
        expect(row.item).toMatchObject({ date: '2026-09-24', amount: 1000, priority: 'MEDIUM' });
        expect(row.item.id).not.toBeNull();
        expect(row.label).toBe('Досуг');
        expect(row.outcome).toBe(`не хватит ${fmtC(2685)}`);
    });

    it('остаток ровно на уровне НЗ — режима нет: брать из НЗ нечего', () => {
        expect(buildGapMode(nz({
            pocket: 0,
            minPoint: { date: '2026-09-24', balance: 5000, drivenBy: null },
        }))).toBeNull();
    });

    it('узкий день впереди — дата словами и будущее время', () => {
        const gap = buildGapMode(owner({ minPoint: { date: '2026-09-26', balance: -3685, drivenBy: null } }));
        expect(gap?.headline).toBe(`26 сентября по плану не хватит ${fmtC(3685)}`);
    });

    it('доход не закрывает разрыв — план требует правки', () => {
        const p = owner();
        p.trajectory[4] = { ...p.trajectory[4], balance: -1200 };
        expect(buildGapMode(p)?.subline).toBe('Даже доход 28.09 не закроет разрыв — план требует правки.');
    });

    it('доход выводит ровно в ноль — разрыв закрыт', () => {
        const p = owner();
        p.trajectory[4] = { ...p.trajectory[4], balance: 0 };
        expect(buildGapMode(p)?.subline).toBe(`Доход 28.09 закроет разрыв, останется ${fmtC(0)}.`);
    });

    it('срок без дохода — о доходе ни слова, хотя точка на конец срока есть', () => {
        // Точка на 24.10 положительная: без проверки «срок заякорен доходом» строка
        // сказала бы «Доход 24.10 закроет разрыв» — о доходе, которого в плане нет.
        const p = owner({
            horizon: { type: 'NEXT_INCOME', endDate: '2026-10-24', label: '30 дней вперёд (нет плановых доходов)', fallback: true },
        });
        p.trajectory.push({ date: '2026-10-24', balance: 5000, income: 0, expense: 0, balanceWithForecast: null, items: [] });
        expect(buildGapMode(p)?.subline).toBeNull();
    });

    it('сдвинуть предлагаются траты до узкого дня, брони последними; без просрочки и синтетики (решение 73, п. 5)', () => {
        const gap = buildGapMode(owner({
            minPoint: { date: '2026-09-26', balance: -3685, drivenBy: null },
            upcoming: [
                row({ date: '2026-09-20', amount: 4000, categoryName: 'Коммуналка', overdue: true, priority: 'HIGH' }),
                row({ date: '2026-09-24', amount: 23600, categoryName: 'Ипотека', priority: 'HIGH' }),
                row({ date: '2026-09-25', amount: 900, categoryName: 'Кафе' }),
                row({ date: '2026-09-26', amount: 1500, categoryName: 'Стрижка', priority: 'LOW' }),
                row({ date: '2026-09-27', amount: 5000, categoryName: 'После узкого дня' }),
                row({ date: '2026-09-25', amount: 7000, id: null, description: 'Взнос: Отпуск' }),
                // Ревью Codex #65: переводу форма ставит «Ожидание» принудительно.
                row({ date: '2026-09-25', amount: 6000, type: 'FUND_TRANSFER', description: 'В копилку: Отпуск' }),
            ],
        }));
        expect(gap?.movable.map(m => m.text.split(' · ')[0])).toEqual(['Стрижка', 'Кафе', 'Ипотека']);
    });

    it('бронь — после ожиданий и хотелок, даже крупнее их; при трёх ожиданиях до неё очередь не доходит', () => {
        const bron = row({ date: '2026-09-24', amount: 50_000, categoryName: 'Ипотека', priority: 'HIGH' });
        const names = (upcoming: UpcomingItem[]) => buildGapMode(owner({ upcoming }))?.movable.map(m => m.text.split(' · ')[0]);
        expect(names([bron, row({ date: '2026-09-24', amount: 900, categoryName: 'Кафе' })])).toEqual(['Кафе', 'Ипотека']);
        expect(names([bron, ...[100, 200, 300].map(a => row({ date: '2026-09-24', amount: a, categoryName: 'Трата ' + a }))]))
            .toEqual(['Трата 300', 'Трата 200', 'Трата 100']);
    });

    it('бронь с прошедшей датой не двигается — у неё «Отметить оплату» и «Не было»', () => {
        const overdue = row({ date: '2026-09-20', amount: 4000, categoryName: 'Коммуналка', overdue: true, priority: 'HIGH' });
        expect(buildGapMode(owner({ upcoming: [overdue, row({ date: '2026-09-24', amount: 900, categoryName: 'Кафе' })] }))
            ?.movable.map(m => m.text.split(' · ')[0])).toEqual(['Кафе']);
    });

    it('не больше трёх строк, крупные первыми', () => {
        const gap = buildGapMode(owner({
            upcoming: [100, 700, 300, 500].map(a => row({ date: '2026-09-24', amount: a, categoryName: 'Трата ' + a })),
        }));
        expect(gap?.movable.map(m => m.text.split(' · ')[0])).toEqual(['Трата 700', 'Трата 500', 'Трата 300']);
    });

    it('своё имя строки точнее категории: «Стрижка», а не «Услуги людские»', () => {
        const gap = buildGapMode(owner({
            upcoming: [row({ date: '2026-09-24', amount: 2000, categoryName: 'Услуги людские', description: 'Стрижка' })],
        }));
        expect(gap?.movable[0].text).toMatch(/^Стрижка · 24\.09 — /);
    });

    it('сдвиг, закрывающий разрыв целиком, — «разрыва не будет»', () => {
        const gap = buildGapMode(owner({
            upcoming: [row({ date: '2026-09-24', amount: 5000, categoryName: 'Отпуск' })],
        }));
        expect(gap?.movable.map(m => m.text)).toEqual([`Отпуск · 24.09 — ${fmtC(5000)} → разрыва не будет`]);
    });

    it('две строки с одним именем различаются датой (ANO-213)', () => {
        // Замер 03.10: «Бензин — 3 300 ₽ → не хватит 38 500 ₽» дважды подряд — непонятно, какой сдвигать.
        const gap = buildGapMode(owner({
            minPoint: { date: '2026-09-26', balance: -3685, drivenBy: null },
            upcoming: [
                row({ date: '2026-09-24', amount: 3300, categoryName: 'Бензин' }),
                row({ date: '2026-09-26', amount: 3300, categoryName: 'Бензин' }),
            ],
        }));
        expect(gap?.movable.map(m => m.text.split(' — ')[0])).toEqual(['Бензин · 24.09', 'Бензин · 26.09']);
    });

    it('новый разрыв — худший день срока: сдвиг поднимает только дни от даты строки, хвост не в счёт', () => {
        // До строки уже −2 500, в день строки −3 000. Сдвиг «Кафе» на 2 000 поднимает день
        // строки до −1 000, а день до неё остаётся −2 500 — он и есть новый разрыв.
        // Хвост за сроком (−9 000 третьего числа) кармашек не вычитает и здесь не считается.
        const p = owner({
            minPoint: { date: '2026-09-25', balance: -3000, drivenBy: null },
            trajectory: [
                { date: '2026-09-24', balance: -2500, income: 0, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-09-25', balance: -3000, income: 0, expense: 500, balanceWithForecast: null, items: [] },
                { date: '2026-09-28', balance: 60000, income: 63000, expense: 0, balanceWithForecast: null, items: [] },
                { date: '2026-10-03', balance: -9000, income: 0, expense: 69000, balanceWithForecast: null, items: [] },
            ],
            upcoming: [row({ date: '2026-09-25', amount: 2000, categoryName: 'Кафе' })],
        });
        expect(buildGapMode(p)?.movable.map(m => m.text)).toEqual([`Кафе · 25.09 — ${fmtC(2000)} → не хватит ${fmtC(2500)}`]);
    });
});

describe('buildGapMode: НЗ задет (ANO-92)', () => {
    it('денег хватает, но меньше НЗ: берём из НЗ, доход восстановит, «Досуг» можно сдвинуть', () => {
        // Сдвиг «Досуга» поднимает дни с 24 по 27.09 до 4 000 — из НЗ остаётся взять 1 000.
        expect(asText(buildGapMode(nz()))).toEqual({
            horizonLabel: 'до дохода 28.09',
            headline: `Сегодня по плану придётся взять из НЗ ${fmtC(2000)}`,
            lead: 'Сегодня по плану придётся взять из НЗ',
            shortfall: 2000,
            subline: `Доход 28.09 восстановит НЗ, останется ${fmtC(70000)}.`,
            moveHeader: 'Можно сдвинуть на после 28.09:',
            movable: [`Досуг · 24.09 — ${fmtC(1000)} → из НЗ ${fmtC(1000)}`],
        });
    });

    it('нехватка важнее НЗ: остаток ниже нуля — счёт от нуля, НЗ число не меняет', () => {
        const gap = buildGapMode(owner({ pocket: -8685, buffer: 5000 }));
        expect(gap?.headline).toBe(`Сегодня по плану не хватает ${fmtC(3685)}`);
        expect(gap?.movable.map(m => m.text)).toEqual([`Досуг · 24.09 — ${fmtC(1000)} → не хватит ${fmtC(2685)}`]);
    });

    it('узкий день впереди — дата словами', () => {
        const gap = buildGapMode(nz({ minPoint: { date: '2026-09-26', balance: 3000, drivenBy: null } }));
        expect(gap?.headline).toBe(`26 сентября по плану придётся взять из НЗ ${fmtC(2000)}`);
    });

    it('доход поднимает выше нуля, но не до НЗ — не восстановит, план требует правки', () => {
        const p = nz();
        p.trajectory[4] = { ...p.trajectory[4], balance: 4000 };
        expect(buildGapMode(p)?.subline).toBe('Даже доход 28.09 не восстановит НЗ — план требует правки.');
    });

    it('доход выводит ровно в НЗ — восстановит', () => {
        const p = nz();
        p.trajectory[4] = { ...p.trajectory[4], balance: 5000 };
        expect(buildGapMode(p)?.subline).toBe(`Доход 28.09 восстановит НЗ, останется ${fmtC(5000)}.`);
    });

    it('сдвиг, после которого НЗ не тронут, — «НЗ цел»', () => {
        const gap = buildGapMode(nz({
            upcoming: [row({ date: '2026-09-24', amount: 3000, categoryName: 'Отпуск' })],
        }));
        expect(gap?.movable.map(m => m.text)).toEqual([`Отпуск · 24.09 — ${fmtC(3000)} → НЗ цел`]);
    });
});
