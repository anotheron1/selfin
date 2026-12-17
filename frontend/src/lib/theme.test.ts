/**
 * Тема (решение 85, П7): выбор «как в системе · светлая · ночная» и что из него выходит.
 * Окружение тестов — node: хранилище, системная тема и <html> — заглушки, события зовутся руками.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { chooseTheme, followTheme, onOtherTabChoice, readChoice, resolveTheme, THEME_CHOICES, THEME_KEY, type ThemeChoice } from './theme';

type Listener = (e: { key?: string | null }) => void;

/** Браузер: что лежит в хранилище, тёмная ли система; слушатели системы и вкладок. */
function browser(stored: string | null, dark: boolean, { broken = false } = {}) {
    const store = new Map<string, string>(stored == null ? [] : [[THEME_KEY, stored]]);
    const html = { dataset: {} as Record<string, string> };
    const system: Listener[] = [];
    const tabs: Listener[] = [];
    const fail = () => { throw new Error('SecurityError'); };
    const env = {
        store,
        html,
        localStorage: {
            getItem: (k: string) => (broken ? fail() : store.get(k) ?? null),
            setItem: (k: string, v: string) => (broken ? fail() : void store.set(k, v)),
            removeItem: (k: string) => (broken ? fail() : void store.delete(k)),
        },
        matchMedia: (q: string) => ({
            get matches() { return q === '(prefers-color-scheme: dark)' && env.dark; },
            // Имя события — часть проверки: подписка не на то событие молчала бы.
            addEventListener: (type: string, l: Listener) => { if (type === 'change') system.push(l); },
        }),
        document: { documentElement: html },
        window: {
            addEventListener: (type: string, l: Listener) => { if (type === 'storage') tabs.push(l); },
            removeEventListener: (type: string, l: Listener) => { if (type === 'storage') tabs.splice(tabs.indexOf(l), 1); },
        },
        dark,
        /** Система сменила тему. */
        flip(next: boolean) { env.dark = next; system.forEach(l => l({})); },
        /** Другая вкладка записала ключ. */
        otherTab(key: string | null, value: string | null) {
            if (key === THEME_KEY) { if (value == null) store.delete(key); else store.set(key, value); }
            tabs.forEach(l => l({ key }));
        },
    };
    vi.stubGlobal('localStorage', env.localStorage);
    vi.stubGlobal('matchMedia', env.matchMedia);
    vi.stubGlobal('document', env.document);
    vi.stubGlobal('window', env.window);
    return env;
}

afterEach(() => vi.unstubAllGlobals());

describe('выбор и тема', () => {
    it('«как в системе» — как система; светлая и ночная — сами, что бы ни стояло в системе', () => {
        expect(resolveTheme('system', true)).toBe('dark');
        expect(resolveTheme('system', false)).toBe('light');
        for (const sys of [true, false]) {
            expect(resolveTheme('light', sys)).toBe('light');
            expect(resolveTheme('dark', sys)).toBe('dark');
        }
    });

    it('в «Настройках» три слова, «как в системе» — первым', () => {
        expect(THEME_CHOICES.map(c => c.label)).toEqual(['Как в системе', 'Светлая', 'Ночная']);
        expect(THEME_CHOICES.map(c => c.value)).toEqual(['system', 'light', 'dark']);
    });
});

describe('что выбрано', () => {
    it('по умолчанию — как в системе', () => {
        browser(null, true);
        expect(readChoice()).toBe('system');
    });

    it('светлая и ночная читаются; чужое значение и закрытое хранилище — как в системе', () => {
        for (const v of ['light', 'dark'] as const) {
            browser(v, false);
            expect(readChoice()).toBe(v);
        }
        for (const junk of ['night', 'system', '']) {
            browser(junk, false);
            expect(readChoice(), junk).toBe('system');
        }
        browser('dark', false, { broken: true });
        expect(readChoice()).toBe('system');
    });
});

describe('выбор в «Настройках»', () => {
    it('ночная — ночь и при светлой системе, и после перезагрузки', () => {
        const b = browser(null, false);
        chooseTheme('dark');
        expect(b.html.dataset.theme).toBe('dark');
        expect(b.store.get(THEME_KEY)).toBe('dark');
    });

    it('светлая — день и при тёмной системе', () => {
        const b = browser('dark', true);
        chooseTheme('light');
        expect(b.html.dataset.theme).toBe('light');
        expect(b.store.get(THEME_KEY)).toBe('light');
    });

    it('«как в системе» снимает выбор и сразу берёт тему системы', () => {
        const b = browser('light', true);
        chooseTheme('system');
        expect(b.store.has(THEME_KEY)).toBe(false);
        expect(b.html.dataset.theme).toBe('dark');
    });

    it('хранилище закрыто — тема всё равно меняется', () => {
        const b = browser(null, false, { broken: true });
        chooseTheme('dark');
        expect(b.html.dataset.theme).toBe('dark');
    });
});

describe('система и другие вкладки', () => {
    it('тему по выбору ставит и приложение — не только скрипт index.html', () => {
        const b = browser('dark', false);
        followTheme();
        expect(b.html.dataset.theme).toBe('dark');
    });

    it('хранилище закрыто — выбор держится и при смене темы системы', () => {
        const b = browser(null, false, { broken: true });
        followTheme();
        chooseTheme('dark');
        b.flip(true);
        b.flip(false);
        expect(b.html.dataset.theme).toBe('dark');
    });

    it('«Настройки» узнают о выборе в другой вкладке и могут отписаться', () => {
        const b = browser(null, false);
        const seen: ThemeChoice[] = [];
        const off = onOtherTabChoice(c => seen.push(c));
        b.otherTab(THEME_KEY, 'light');
        b.otherTab('selfin.sandbox.v1.x', null);
        off();
        b.otherTab(THEME_KEY, 'dark');
        expect(seen).toEqual(['light']);
    });

    it('«как в системе» идёт за системой без перезагрузки', () => {
        const b = browser(null, false);
        followTheme();
        b.flip(true);
        expect(b.html.dataset.theme).toBe('dark');
        b.flip(false);
        expect(b.html.dataset.theme).toBe('light');
    });

    it('выбранная тема за системой не идёт', () => {
        const b = browser('light', false);
        followTheme();
        b.flip(true);
        expect(b.html.dataset.theme).toBe('light');
    });

    it('выбор в другой вкладке — и здесь; чужой ключ тему не трогает', () => {
        const b = browser(null, false);
        followTheme();
        b.otherTab(THEME_KEY, 'dark');
        expect(b.html.dataset.theme).toBe('dark');
        b.html.dataset.theme = 'mark';
        b.otherTab('selfin.sandbox.v1.x', null);
        expect(b.html.dataset.theme).toBe('mark');
        b.otherTab(THEME_KEY, null);
        expect(b.html.dataset.theme).toBe('light');
    });
});

describe('index.html: тема до первой отрисовки', () => {
    const html = readFileSync(new URL('../../index.html', import.meta.url), 'utf8');
    const script = /<script>([\s\S]*?)<\/script>/.exec(html)?.[1] ?? '';

    /** Что поставит скрипт страницы при этом хранилище и этой системе. */
    function firstPaint(stored: string | null, dark: boolean, opts?: { broken?: boolean }) {
        const b = browser(stored, dark, opts);
        new Function('localStorage', 'matchMedia', 'document', script)(b.localStorage, b.matchMedia, b.document);
        return b.html.dataset.theme;
    }

    it('скрипт есть и стоит до приложения', () => {
        expect(script).toContain(THEME_KEY);
        expect(html.indexOf(script)).toBeLessThan(html.indexOf('/src/main.tsx'));
    });

    it('ставит то же, что lib/theme.ts, при любом хранилище и любой системе', () => {
        for (const stored of [null, 'light', 'dark', 'system', 'night']) {
            for (const dark of [true, false]) {
                browser(stored, dark);
                const want = resolveTheme(readChoice(), dark);
                expect(firstPaint(stored, dark), `${stored} / ${dark}`).toBe(want);
            }
        }
        for (const dark of [true, false]) {
            expect(firstPaint('light', dark, { broken: true })).toBe(resolveTheme('system' as ThemeChoice, dark));
        }
    });

    it('класс dark у <html> снят: Tailwind им ничего не включал, а тему держит data-theme', () => {
        expect(html).not.toMatch(/<html[^>]*class=/);
    });
});

describe('проводка', () => {
    const source = (file: string) => readFileSync(new URL(file, import.meta.url), 'utf8');

    it('«Настройки» показывают то, что выбрано, и нажатие ставит тему, а не только отметку', async () => {
        browser('dark', false);
        const { renderToStaticMarkup } = await import('react-dom/server');
        const { createElement } = await import('react');
        const { MemoryRouter } = await import('react-router-dom');
        const { default: Settings } = await import('../pages/Settings');
        const html = renderToStaticMarkup(createElement(MemoryRouter, null, createElement(Settings)));
        for (const c of THEME_CHOICES) expect(html).toContain(c.label);
        const checked = (html.match(/<input[^>]*name="theme"[^>]*>/g) ?? []).filter(i => i.includes("checked"));
        expect(checked).toHaveLength(1);
        expect(checked[0]).toContain('value="dark"');
        const settings = source('../pages/Settings.tsx');
        expect(settings).toMatch(/onChange=\{v => \{ chooseTheme\(v as ThemeChoice\); setTheme\(v as ThemeChoice\); \}\}/);
        // Выбор в другой вкладке — и отметка здесь; отписка — при уходе с экрана.
        expect(settings).toMatch(/useEffect\(\(\) => onOtherTabChoice\(setTheme\), \[\]\)/);
    });

    it('приложение следит за системой и другими вкладками с запуска', () => {
        expect(source('../main.tsx')).toMatch(/^followTheme\(\)/m);
    });

    it('родные поля и списки — в цвет темы: color-scheme у обеих', () => {
        const css = source('../index.css');
        expect(css).toMatch(/:root \{ color-scheme: light; \}/);
        expect(css).toMatch(/\[data-theme="dark"\] \{ color-scheme: dark; \}/);
    });
});
