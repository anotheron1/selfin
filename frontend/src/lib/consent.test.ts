/**
 * Согласие (ANO-196): код ответа «нужна галочка», одна версия текста на экране, сервере и в инструментах, и сторожа
 * по исходнику — экран входа, 403 в клиенте, страницы текстов. Компонентов в тестах нет (окружение node), поэтому
 * проводку экрана сторож читает в исходнике.
 *
 * Спека: docs/superpowers/specs/2026-10-18-consent-design.md
 */
import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { CONSENT_VERSION, needsConsent, OPERATOR } from './consent';

const source = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

describe('согласие: код ответа', () => {
    it('галочка нужна только на 403 с CONSENT_REQUIRED', () => {
        expect(needsConsent(403, ['CONSENT_REQUIRED'])).toBe(true);
        expect(needsConsent(403, [])).toBe(false);
        expect(needsConsent(401, ['CONSENT_REQUIRED'])).toBe(false);
    });
});

describe('согласие: версия текста одна на экране, сервере и в инструментах', () => {
    it('Consent.CURRENT на сервере — та же', () => {
        const java = source('../../../backend/src/main/java/ru/selfin/backend/service/Consent.java');
        expect(java.match(/CURRENT = "([^"]+)"/)?.[1]).toBe(CONSENT_VERSION);
    });

    it('CONSENT_VERSION в tools/keycloak-token.mjs — та же', () => {
        const tools = source('../../../tools/keycloak-token.mjs');
        expect(tools.match(/CONSENT_VERSION = '([^']+)'/)?.[1]).toBe(CONSENT_VERSION);
    });
});

describe('согласие: проводка экрана', () => {
    it('без галочки кнопка Telegram неактивна; галочка уходит на сервер до перехода на вход', () => {
        const signIn = source('../pages/SignIn.tsx');
        // Своей кнопке — не кнопке стенда: у неё то же условие (stand.test.ts).
        expect(signIn).toMatch(/disabled=\{!agreed \|\| busy\} onClick=\{\(\) => signIn\(SIGN_IN_WITH_TELEGRAM\)\}/);
        // Адрес перехода — параметром: тем же путём идёт кнопка стенда (stand.test.ts). Адрес сверяется вместе с
        // подписью кнопки — иначе перепутанные адреса двух кнопок сторож бы пропустил.
        expect(signIn).toMatch(/onClick=\{\(\) => signIn\(SIGN_IN_WITH_TELEGRAM\)\}>Войти через Telegram</);
        expect(signIn).toMatch(/await giveConsent\(\);\s*window\.location\.assign\(to\)/);
    });

    it('на 403 «нужно согласие» клиент уводит на экран входа', () => {
        expect(source('../api/client.ts'))
            .toMatch(/if \(needsConsent\(res\.status, details\)\) \{[^}]*window\.location\.assign\(SIGN_IN_SCREEN\)/);
    });

    it('политика и согласие открываются без входа и без навигации приложения', () => {
        const app = source('../App.tsx');
        expect(app).toMatch(/'\/privacy': \(\) => <Privacy \/>/);
        expect(app).toMatch(/'\/consent': \(\) => <ConsentText \/>/);
    });
});

describe('согласие: тексты', () => {
    const legal = source('../pages/Legal.tsx');

    it('политика — шесть разделов рекомендаций Роскомнадзора', () => {
        for (const section of ['1. Общие положения', '2. Цели сбора', '3. Правовые основания', '4. Какие данные',
            '5. Как обрабатываются', '6. Уточнение, удаление и ответы на запросы']) {
            expect(legal).toContain(section);
        }
    });

    it('оператор назван и куда писать — сказано: заглушек в текстах нет (ревью Codex на #173)', () => {
        expect(`${OPERATOR.name} ${OPERATOR.contact}`).not.toMatch(/[[\]]/);
        expect(OPERATOR.contact).toMatch(/@\w+/);
    });

    it('согласие говорит честно: где данные, кто имеет доступ, как отозвать и за сколько удаляем', () => {
        for (const point of ['Цели:', 'Какие данные:', 'Что с ними делают:', 'Где хранятся:', 'Срок:', 'Как отозвать:',
            'за пределами Российской Федерации', 'технический доступ', 'в течение 30 дней']) {
            expect(legal).toContain(point);
        }
    });

    it('дни визита названы и в политике, и в согласии: какие данные и зачем (ANO-102)', () => {
        const consentText = legal.slice(legal.indexOf('export function ConsentText'));
        const policy = legal.slice(0, legal.indexOf('export function ConsentText'));
        expect(policy).toContain('дни, когда человек открывал сервис');
        expect(policy).toContain('как часто сервисом пользуются');
        expect(consentText).toContain('дни, когда я открывал сервис');
        expect(consentText).toContain('подсказка после перерыва');
    });

    it('копии названы честно и в политике, и в согласии: каждую ночь, на том же сервере, 7 дней, без шифрования (ANO-241)', () => {
        // Каждый документ — по отдельности: фраза, найденная в одном, не должна прикрывать её отсутствие в другом.
        // Пробелы и переносы схлопнуты, как их схлопывает экран: фраза в исходнике может лечь на две строки.
        const flat = (text: string) => text.replace(/\s+/g, ' ');
        const consentText = flat(legal.slice(legal.indexOf('export function ConsentText')));
        const policy = flat(legal.slice(0, legal.indexOf('export function ConsentText')));
        for (const point of ['Резервная копия делается каждую ночь и хранится на том же сервере 7 дней',
            'Она не шифруется', 'Резервные копии хранятся 7 дней', 'из резервных копий данные уходят не позже чем через 7 дней',
            'хранится в журнале удалений']) {
            expect(policy).toContain(point);
        }
        for (const point of ['Там же каждую ночь делается резервная копия', 'хранится 7 дней и не шифруется',
            'из резервных копий тоже']) {
            expect(consentText).toContain(point);
        }
        // Шифрования и внешнего хранилища на запуске нет (решение 24.10, ANO-239) — обещать их нельзя ни в одном документе.
        for (const gone of ['внешн', 'зашифрован', 'ключом']) {
            expect(policy).not.toContain(gone);
            expect(consentText).not.toContain(gone);
        }
        expect(policy).toContain('Редакция от 25 октября 2026 года');
        expect(CONSENT_VERSION).toBe('2026-10-25');
    });
});
