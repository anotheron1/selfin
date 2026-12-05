/**
 * Экран и время (срез 3, п. 8, ANO-256, ANO-126): вернулся на вкладку или в приложение после паузы — экран
 * перечитывается, так видна запись с телефона; ушёл из журнала и вернулся в той же вкладке — тот же месяц и прокрутка.
 */

/** Пауза, после которой экран перечитывается: сервер о переменах сам не сообщает. */
export const PAUSE_MS = 60_000;

/** Вкладку прятали минуту и дольше. hiddenAt — когда спрятали; null — не прятали. */
export const returnedAfterPause = (hiddenAt: number | null, now: number): boolean =>
    hiddenAt != null && now - hiddenAt >= PAUSE_MS;

/** Что раскрыто в журнале: список дня, выбранная дата и недели — без этого прокрутка вернула бы не к тем строкам. */
export interface JournalOpen { ahead: boolean; weeks: Record<string, boolean>; date?: string; railScroll?: number }

export interface JournalPosition { year: number; month: number; scroll: number; open?: JournalOpen }

const isOpen = (o: unknown): o is JournalOpen => {
    const x = o as JournalOpen | null;
    return !!x && typeof x.ahead === 'boolean' && !!x.weeks && typeof x.weeks === 'object'
        && Object.values(x.weeks).every((v) => typeof v === 'boolean')
        && (x.date == null || /^\d{4}-\d{2}-\d{2}$/.test(x.date))
        && (x.railScroll == null || typeof x.railScroll === 'number');
};

type Store = Pick<Storage, 'getItem' | 'setItem'> | null;

const KEY = 'journal-position';

/** sessionStorage, если он есть: в приватном окне и в превью он бросает. */
export function sessionStore(): Store {
    try { return globalThis.sessionStorage ?? null; } catch { return null; }
}

export function saveJournalPosition(store: Store, p: JournalPosition) {
    try { store?.setItem(KEY, JSON.stringify(p)); } catch { /* хранилище недоступно — позиция просто не запомнится */ }
}

export function readJournalPosition(store: Store): JournalPosition | null {
    try {
        const p = JSON.parse(store?.getItem(KEY) ?? 'null');
        const ok = p && Number.isInteger(p.year) && Number.isInteger(p.month) && p.month >= 0 && p.month <= 11
            && typeof p.scroll === 'number';
        if (!ok) return null;
        return isOpen(p.open) ? { year: p.year, month: p.month, scroll: p.scroll, open: p.open } : { year: p.year, month: p.month, scroll: p.scroll };
    } catch {
        return null;
    }
}
