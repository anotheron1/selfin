import type { PocketResponse } from '../types/api';
import { LatestRequests } from './latestRequests';

export interface TodayPeriodState<P extends string> {
    /** Выбранный срок (активный чип). */
    period: P;
    /** Данные строго для текущего `period`; `null`, пока новый срок грузится или упал. */
    data: PocketResponse | null;
    /** Последний запрос текущего `period` завершился ошибкой. */
    loadFailed: boolean;
    /** Был хотя бы один успешный ответ: позволяет оставлять чипы сроков доступными при переключении и ошибке. */
    ready: boolean;
}

export interface TodayPeriodLoader<P extends string> {
    getState: () => TodayPeriodState<P>;
    /** Переключить срок: немедленно скрывает данные прежнего срока, чтобы они не выдавались за новый выбор. */
    select: (period: P) => Promise<void>;
    /** Перечитать текущий срок: сохраняет его собственные данные видимыми до прихода обновления. */
    reload: () => Promise<void>;
}

export interface TodayReadHooks<TTicket> {
    beforeRead: () => TTicket;
    onSuccess: (ticket: TTicket, data: PocketResponse) => boolean | void;
    onError: (ticket: TTicket) => void;
}

export function createTodayPeriodLoader<P extends string, TTicket = never>(opts: {
    initialPeriod: P;
    scopeOf: (period: P) => string | undefined;
    fetcher: (scope?: string) => Promise<PocketResponse>;
    onState: (state: TodayPeriodState<P>) => void;
    hooks?: TodayReadHooks<TTicket>;
}): TodayPeriodLoader<P> {
    const reads = new LatestRequests();
    let state: TodayPeriodState<P> = {
        period: opts.initialPeriod,
        data: null,
        loadFailed: false,
        ready: false,
    };

    const emit = (next: TodayPeriodState<P>) => {
        state = next;
        opts.onState(next);
    };

    const run = (period: P, keepData: boolean): Promise<void> => {
        const req = reads.start('pocket');
        const ticket = opts.hooks ? { value: opts.hooks.beforeRead() } : null;
        emit({
            period,
            data: keepData && state.period === period ? state.data : null,
            loadFailed: false,
            ready: state.ready,
        });
        return opts.fetcher(opts.scopeOf(period)).then(
            data => {
                if (!reads.isLatest('pocket', req)) return;
                if (ticket && opts.hooks?.onSuccess(ticket.value, data) === false) return;
                emit({ period, data, loadFailed: false, ready: true });
            },
            () => {
                if (!reads.isLatest('pocket', req)) return;
                if (ticket) opts.hooks?.onError(ticket.value);
                emit({
                    period,
                    data: keepData && state.period === period ? state.data : null,
                    loadFailed: true,
                    ready: state.ready,
                });
            },
        );
    };

    return {
        getState: () => state,
        select: period => run(period, false),
        reload: () => run(state.period, true),
    };
}

