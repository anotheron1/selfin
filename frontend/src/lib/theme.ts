/**
 * Тема (решение 85): «как в системе · светлая · ночная», по умолчанию — как в системе.
 *
 * Выбор хранит браузер, а не учётная запись: тема системы тоже своя у каждого устройства, а вход и «Правовое»
 * открываются до входа. Перед сеансами этапа 5 на компьютере владельца ставится «светлая» (решение 36) — у браузера,
 * какой бы человек ни вошёл. Спека — 2026-12-17-p7-night-theme.md.
 *
 * Первую тему ставит скрипт в index.html до первой отрисовки — иначе ночью мигал бы светлый лист. Он повторяет
 * readChoice и resolveTheme; совпадение держит theme.test.ts, выполняя сам скрипт.
 */
export type ThemeChoice = 'system' | 'light' | 'dark';
export type Theme = 'light' | 'dark';

export const THEME_KEY = 'selfin.theme';

export const THEME_CHOICES: readonly { value: ThemeChoice; label: string }[] = [
    { value: 'system', label: 'Как в системе' },
    { value: 'light', label: 'Светлая' },
    { value: 'dark', label: 'Ночная' },
];

export function resolveTheme(choice: ThemeChoice, systemDark: boolean): Theme {
    if (choice !== 'system') return choice;
    return systemDark ? 'dark' : 'light';
}

/** Ключа нет, он чужой или хранилище закрыто (приватный режим) — «как в системе». */
export function readChoice(): ThemeChoice {
    try {
        const v = localStorage.getItem(THEME_KEY);
        return v === 'light' || v === 'dark' ? v : 'system';
    } catch {
        return 'system';
    }
}

const systemDark = () => matchMedia('(prefers-color-scheme: dark)');

function apply(choice: ThemeChoice): void {
    document.documentElement.dataset.theme = resolveTheme(choice, systemDark().matches);
}

/** Выбор в «Настройках»: «как в системе» — без ключа, тема дальше идёт за системой. */
export function chooseTheme(choice: ThemeChoice): void {
    try {
        if (choice === 'system') localStorage.removeItem(THEME_KEY);
        else localStorage.setItem(THEME_KEY, choice);
    } catch {
        /* хранилище закрыто — тема меняется до перезагрузки */
    }
    apply(choice);
}

/**
 * Тема идёт за системой, пока выбрано «как в системе», — без перезагрузки; выбор в одной вкладке — сразу
 * и в остальных, как записи (срез 3, п. 8).
 */
export function followTheme(): void {
    systemDark().addEventListener('change', () => apply(readChoice()));
    window.addEventListener('storage', e => { if (e.key === THEME_KEY) apply(readChoice()); });
}
