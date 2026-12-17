/**
 * Сторож решения 45: старые экраны берут цвета и шрифт дизайн-системы через свои прежние переменные.
 * Тёмное значение, вернувшееся в одну переменную, не падает — экран просто снова темнеет кусками.
 * Спека: docs/superpowers/specs/2026-11-15-slice1-app-frame-design.md.
 */
import { describe, expect, it } from 'vitest';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const SRC = fileURLToPath(new URL('.', import.meta.url));
const css = readFileSync(join(SRC, 'index.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');

function walk(dir: string): string[] {
    return readdirSync(dir).flatMap((name) => {
        const path = join(dir, name);
        return statSync(path).isDirectory() ? walk(path) : [path];
    });
}

describe('цвета и шрифт старых экранов — из дизайн-системы (решение 45)', () => {
    it('каждая --color-* — ссылка на --sf-*', () => {
        const vars = [...css.matchAll(/(--color-[\w-]+)\s*:\s*([^;]+);/g)];
        expect(vars.length).toBeGreaterThanOrEqual(10);
        for (const [, name, value] of vars) expect(value.trim(), name).toMatch(/^var\(--sf-[\w-]+\)$/);
    });

    it('фон shadcn — бумага, текст — чернила', () => {
        expect(css).toMatch(/--background:\s*40 100% 98%;/);
        expect(css).toMatch(/--foreground:\s*90 11% 15%;/);
    });

    it('переменные shadcn — тройки HSL токенов своей темы, днём и ночью (П7): правка цвета в tokens.css без правки здесь — красная', () => {
        const read = (file: string) => readFileSync(join(SRC, file), 'utf8').replace(/\r\n/g, '\n');
        /** Тело блока: селектор с «{» в конце строки — «:root { --nav-height… }» одной строкой не он. */
        const body = (text: string, selector: string) => {
            const at = text.indexOf(`${selector} {\n`);
            expect(at, selector).toBeGreaterThan(-1);
            return text.slice(at).split('}')[0];
        };
        const indexCss = read('index.css');
        const tokens = read('ds/tokens.css');
        const theme = (selector: string) => new Map([...body(tokens, selector)
            .matchAll(/--sf-([\w-]+)\s*:\s*(#[0-9A-Fa-f]{6})/g)].map((m) => [m[1], m[2]]));
        const hsl = (hex: string) => {
            const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255);
            const hi = Math.max(r, g, b), lo = Math.min(r, g, b), l = (hi + lo) / 2, d = hi - lo;
            const s = d === 0 ? 0 : l > 0.5 ? d / (2 - hi - lo) : d / (hi + lo);
            const h = d === 0 ? 0 : (hi === r ? (g - b) / d + (g < b ? 6 : 0) : hi === g ? (b - r) / d + 2 : (r - g) / d + 4) * 60;
            return `${Math.round(h)} ${Math.round(s * 100)}% ${Math.round(l * 100)}%`;
        };
        for (const [block, selector] of [['  :root', ':root,\n[data-theme="light"]'], ['  :root[data-theme="dark"]', '[data-theme="dark"]']]) {
            const set = theme(selector);
            const lines = [...body(indexCss, block)
                .matchAll(/(--[\w-]+):\s*(\d+ \d+% \d+%);\s*\/\*\s*([\w-]+)/g)];
            expect(lines.length, block).toBe(19);
            for (const [, name, triple, token] of lines) expect(triple, `${block.trim()} ${name} = ${token}`).toBe(hsl(set.get(token)!));
        }
    });

    it('страница — бумагой и Geologica, Inter не грузится', () => {
        expect(css).not.toMatch(/Inter/);
        expect(css).toMatch(/body\s*\{[^}]*background-color:\s*var\(--sf-page\)/);
        expect(css).toMatch(/body\s*\{[^}]*font-family:\s*'Geologica'/);
    });

    it('старого фиолетового нет ни в коде, ни в стилях', () => {
        const hits = walk(SRC).filter((p) => /\.(tsx?|css)$/.test(p) && !/\.test\.tsx?$/.test(p))
            .filter((p) => /#6c63ff|#9f8cff|#8f86ff|108,\s*99,\s*255/i.test(readFileSync(p, 'utf8')));
        expect(hits).toEqual([]);
    });
});
