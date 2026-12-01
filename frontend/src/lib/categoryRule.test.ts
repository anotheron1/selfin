/**
 * Сторож правила категории (срез 3, п. 15, ANO-180; правила продукта 5 и 12): текст над «Новая категория» и лист
 * «Как делить категории» говорят, как делить, а не судят, как человек завёл. Текст — одна константа: в других
 * файлах его нет, экран берёт его отсюда.
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { CATEGORY_CREDIT, CATEGORY_RULE, CATEGORY_STARTER } from './categoryRule';

const SRC = fileURLToPath(new URL('..', import.meta.url));
const source = readFileSync(new URL('./categoryRule.ts', import.meta.url), 'utf8');
/** Только строки: комментарии слово-приговор назвать могут. */
const strings = (src: string) => [...src.replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '').matchAll(/'([^']*)'/g)].map(m => m[1]).join(' ');

/** Основы слов-приговоров: оценка того, как человек завёл категории, а не подсказка, как делить. */
const VERDICTS = [
    'неправильн', 'неверн', 'ошиб', 'лишн', 'зря', 'плох', 'нельзя', 'должн', 'обязан', 'не надо', 'не стоит',
    'бессмысл', 'мусор', 'беспоряд', 'хаос', 'не умеешь', 'запута',
];

const walk = (dir: string): string[] => readdirSync(dir).flatMap(n => {
    const p = join(dir, n);
    return statSync(p).isDirectory() ? walk(p) : /\.tsx?$/.test(n) && !/\.test\.tsx?$/.test(n) ? [p] : [];
});

describe('правило категории', () => {
    it('без слов-приговоров', () => {
        const text = strings(source).toLowerCase();
        expect(text.length).toBeGreaterThan(200);
        for (const v of VERDICTS) expect(text, v).not.toContain(v);
    });

    it('текст правила — одна константа: на экран идёт из lib/categoryRule', () => {
        const head = CATEGORY_RULE.slice(0, 40);
        const holders = walk(SRC).filter(p => readFileSync(p, 'utf8').includes(head));
        expect(holders.map(p => p.slice(SRC.length).replace(/\\/g, '/'))).toEqual(['lib/categoryRule.ts']);
        const section = readFileSync(new URL('../components/CategoriesSection.tsx', import.meta.url), 'utf8');
        expect(section).toContain('{CATEGORY_RULE}');
        expect(section).toContain('{CATEGORY_SPLIT_TITLE}');
    });
});

describe('«Как делить категории»: стартовый набор и кредиты (решение 73, п. 14)', () => {
    it('таблица — тот же набор расходов, что заводит регистрация, в том же составе', () => {
        const java = readFileSync(new URL('../../../backend/src/main/java/ru/selfin/backend/service/Registration.java', import.meta.url), 'utf8');
        const block = java.slice(java.indexOf('CORE = List.of('), java.indexOf('));', java.indexOf('CORE = List.of(')));
        const core = [...block.matchAll(/new Seed\("([^"]+)", EXPENSE/g)].map(m => m[1]);
        expect(core).toHaveLength(13);
        expect(CATEGORY_STARTER.map(c => c.name).sort()).toEqual([...core].sort());
        expect(CATEGORY_STARTER.every(c => c.what.length > 0)).toBe(true);
    });

    it('платёж по кредиту — «Обязательные платежи», кредит из «Примерить» — «Кредит»; погашение кредитки скопом не пишется', () => {
        const text = CATEGORY_CREDIT.join(' ');
        expect(text).toContain('Платёж по кредиту — в «Обязательные платежи»');
        expect(text).toContain('заведённый в «Примерить», сам пишет свои платежи в «Кредит»');
        expect(text).toContain('Гасишь кредитку скопом — погашение не записывай');
    });

    it('лист показывает таблицу и строки о кредитах', () => {
        const section = readFileSync(new URL('../components/CategoriesSection.tsx', import.meta.url), 'utf8');
        expect(section).toContain('{CATEGORY_STARTER.map(c => (');
        expect(section).toContain('{CATEGORY_CREDIT.map(t => <p');
        expect(section).toContain('{CATEGORY_STARTER_TITLE}');
    });
});
