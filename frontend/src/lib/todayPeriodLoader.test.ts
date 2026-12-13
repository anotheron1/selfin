import { describe, expect, it, vi } from 'vitest';
import { createTodayPeriodLoader, type TodayPeriodState } from './todayPeriodLoader';
import type { PocketResponse } from '../types/api';

type TestPeriod = 'NEXT' | 'SECOND_INCOME' | 'MONTHS:3' | 'MONTHS:6';
const SCOPES: Record<TestPeriod, string | undefined> = {
    NEXT: undefined,
    SECOND_INCOME: 'SECOND_INCOME',
    'MONTHS:3': 'MONTHS:3',
    'MONTHS:6': 'MONTHS:6',
};

function deferred<T>() {
    let resolve!: (v: T) => void;
    let reject!: (e: unknown) => void;
    const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
    return { promise, resolve, reject };
}

const makePocket = (endDate: string, label: string, pocket: number): PocketResponse => ({
    pocket,
    currentBalance: 50_000,
    buffer: 0,
    checkpointDate: '2026-11-12',
    horizon: { type: 'NEXT_INCOME', endDate, label, fallback: false },
    minPoint: { date: '2026-11-24', balance: pocket, drivenBy: null },
    minPointWithForecast: null,
    breakdown: [],
    trajectory: [{ date: '2026-11-17', balance: 50_000, income: 0, expense: 0, balanceWithForecast: null, items: [] }],
    wishlistCandidates: [],
    upcoming: [],
    pocketAfterCreditRestore: null,
    pocketWithDeposits: null,
    pocketWithForecast: null,
    planHasExpectations: true,
});

describe('createTodayPeriodLoader — быстрые переходы и ошибки без показа прежнего срока', () => {
    it('быстрый переход NEXT → SECOND_INCOME → MONTHS:3: прежний срок скрывается сразу, запоздавший ответ отбрасывается', async () => {
        const nextReq = deferred<PocketResponse>();
        const secondReq = deferred<PocketResponse>();
        const monthsReq = deferred<PocketResponse>();
        const calls: (string | undefined)[] = [];
        const states: TodayPeriodState<TestPeriod>[] = [];

        const fetcher = (scope?: string) => {
            calls.push(scope);
            if (scope === undefined) return nextReq.promise;
            if (scope === 'SECOND_INCOME') return secondReq.promise;
            return monthsReq.promise;
        };

        const loader = createTodayPeriodLoader({
            initialPeriod: 'NEXT' as TestPeriod,
            scopeOf: p => SCOPES[p],
            fetcher,
            onState: s => states.push(s),
        });

        // 1. Первая загрузка NEXT
        const p1 = loader.reload();
        expect(loader.getState()).toEqual({ period: 'NEXT', data: null, loadFailed: false, ready: false });
        const nextData = makePocket('2026-11-25', 'до дохода 25.11', 17_000);
        nextReq.resolve(nextData);
        await p1;
        expect(loader.getState()).toEqual({ period: 'NEXT', data: nextData, loadFailed: false, ready: true });

        // 2. Переключение NEXT → SECOND_INCOME сразу сбрасывает данные NEXT (не выдаёт их за 2-й доход)
        const p2 = loader.select('SECOND_INCOME');
        expect(loader.getState()).toEqual({ period: 'SECOND_INCOME', data: null, loadFailed: false, ready: true });

        // 3. Не дожидаясь SECOND_INCOME, переключаем на MONTHS:3
        const p3 = loader.select('MONTHS:3');
        expect(loader.getState()).toEqual({ period: 'MONTHS:3', data: null, loadFailed: false, ready: true });
        expect(calls).toEqual([undefined, 'SECOND_INCOME', 'MONTHS:3']);

        // 4. Запоздавший ответ SECOND_INCOME приходит позже переключения — игнорируется
        const secondData = makePocket('2026-12-25', 'до 2-го дохода 25.12', 12_000);
        secondReq.resolve(secondData);
        await p2;
        expect(loader.getState()).toEqual({ period: 'MONTHS:3', data: null, loadFailed: false, ready: true });

        // 5. Приходит актуальный ответ MONTHS:3
        const monthsData = makePocket('2027-02-17', '3 мес (до 17.02)', 9_000);
        monthsReq.resolve(monthsData);
        await p3;
        expect(loader.getState()).toEqual({ period: 'MONTHS:3', data: monthsData, loadFailed: false, ready: true });
    });

    it('ошибка нового запроса после переключения NEXT → MONTHS:3: данные NEXT не возвращаются под активным чипом MONTHS:3', async () => {
        const nextReq = deferred<PocketResponse>();
        const failedMonthsReq = deferred<PocketResponse>();
        const retryMonthsReq = deferred<PocketResponse>();
        let monthsAttempt = 0;

        const fetcher = (scope?: string) => {
            if (scope === undefined) return nextReq.promise;
            monthsAttempt++;
            return monthsAttempt === 1 ? failedMonthsReq.promise : retryMonthsReq.promise;
        };

        const loader = createTodayPeriodLoader({
            initialPeriod: 'NEXT' as TestPeriod,
            scopeOf: p => SCOPES[p],
            fetcher,
            onState: () => {},
        });

        const p1 = loader.reload();
        nextReq.resolve(makePocket('2026-11-25', 'до дохода 25.11', 17_000));
        await p1;

        const p2 = loader.select('MONTHS:3');
        expect(loader.getState().data).toBeNull();
        failedMonthsReq.reject(new Error('network down'));
        await p2;

        // Под активным MONTHS:3 данных NEXT нет; ready остаётся true, чтобы чипы сроков и «Повторить» работали.
        expect(loader.getState()).toEqual({
            period: 'MONTHS:3',
            data: null,
            loadFailed: true,
            ready: true,
        });

        // Повтор загружает MONTHS:3 успешно
        const p3 = loader.reload();
        const monthsData = makePocket('2027-02-17', '3 мес (до 17.02)', 8_500);
        retryMonthsReq.resolve(monthsData);
        await p3;
        expect(loader.getState()).toEqual({
            period: 'MONTHS:3',
            data: monthsData,
            loadFailed: false,
            ready: true,
        });
    });

    it('запоздавшая ошибка отменённого срока не затирает загрузку и данные нового срока и не вызывает onError', async () => {
        const secondReq = deferred<PocketResponse>();
        const monthsReq = deferred<PocketResponse>();
        const onSuccess = vi.fn();
        const onError = vi.fn();
        let nextTicket = 0;

        const loader = createTodayPeriodLoader({
            initialPeriod: 'NEXT' as TestPeriod,
            scopeOf: p => SCOPES[p],
            fetcher: scope => (scope === 'SECOND_INCOME' ? secondReq.promise : monthsReq.promise),
            onState: () => {},
            hooks: {
                beforeRead: () => ({ id: ++nextTicket }),
                onSuccess,
                onError,
            },
        });

        const pSecond = loader.select('SECOND_INCOME');
        const pMonths = loader.select('MONTHS:3');

        secondReq.reject(new Error('timeout'));
        await pSecond;
        expect(onError).not.toHaveBeenCalled();
        expect(loader.getState()).toEqual({ period: 'MONTHS:3', data: null, loadFailed: false, ready: false });

        const monthsData = makePocket('2027-02-17', '3 мес (до 17.02)', 14_000);
        monthsReq.resolve(monthsData);
        await pMonths;
        expect(onSuccess).toHaveBeenCalledWith({ id: 2 }, monthsData);
        expect(loader.getState()).toEqual({ period: 'MONTHS:3', data: monthsData, loadFailed: false, ready: true });
    });

    it('обновление того же срока оставляет его данные на экране, а уход на другой срок отбрасывает старое обновление', async () => {
        const first = deferred<PocketResponse>();
        const refresh = deferred<PocketResponse>();
        const second = deferred<PocketResponse>();
        let nextCalls = 0;

        const loader = createTodayPeriodLoader({
            initialPeriod: 'NEXT' as TestPeriod,
            scopeOf: p => SCOPES[p],
            fetcher: scope => {
                if (scope === 'SECOND_INCOME') return second.promise;
                nextCalls++;
                return nextCalls === 1 ? first.promise : refresh.promise;
            },
            onState: () => {},
        });

        const nextData = makePocket('2026-11-25', 'до дохода 25.11', 17_000);
        const p1 = loader.reload();
        first.resolve(nextData);
        await p1;

        // Обновление того же NEXT держит его собственные данные видимыми
        const pRefresh = loader.reload();
        expect(loader.getState()).toEqual({ period: 'NEXT', data: nextData, loadFailed: false, ready: true });

        // Переключение на SECOND_INCOME во время обновления очищает data и отменяет старое обновление
        const pSwitch = loader.select('SECOND_INCOME');
        expect(loader.getState().data).toBeNull();
        refresh.resolve(makePocket('2026-11-25', 'до дохода 25.11', 19_000));
        await pRefresh;
        expect(loader.getState()).toEqual({ period: 'SECOND_INCOME', data: null, loadFailed: false, ready: true });

        const secondData = makePocket('2026-12-25', 'до 2-го дохода 25.12', 11_000);
        second.resolve(secondData);
        await pSwitch;
        expect(loader.getState().data).toBe(secondData);
    });
});

