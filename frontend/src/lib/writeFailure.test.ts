import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import ts from 'typescript';
import { FUND_CLOSED } from './fundMovement';
import {
    DELETE_FAILED, FUND_HOLDS_MONEY, WRITE_FAILED,
    asksWhereMoney, attempt, deleteFailure, deleteTogether, dismissFailure, writeFailure,
} from './writeFailure';

const lost = () => new TypeError('Failed to fetch');
/** Отказ, как его бросает api/client.ts: статус, коды и английский текст сервера в сообщении. */
const refused = (status: number, ...details: string[]) => ({
    status, details,
    message: `API error: ${status} /wishlist/items/1/convert — Unsupported target for WISHLIST source: FUND_WITH_CREDIT`,
});
const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

/**
 * ANO-141, ANO-170. Отказ записи доходит до человека словами продукта — не текстом сервера
 * (он по-английски, ANO-203) и не догадкой про поля (правило 5). Замер 28.09 — спека
 * 2026-09-28-wishlist-write-errors-design.md.
 */
describe('фраза отказа записи', () => {
    it('обрыв связи — «Не записалось — попробуйте ещё раз»: повтор безопасен (ANO-192)', () => {
        expect(WRITE_FAILED).toBe('Не записалось — попробуйте ещё раз');
        expect(writeFailure(lost())).toBe(WRITE_FAILED);
    });

    it('отказ сервера без кода — та же фраза, текст сервера на экран не идёт', () => {
        const msg = writeFailure(refused(400));
        expect(msg).toBe(WRITE_FAILED);
        expect(msg).not.toContain('Unsupported');
    });

    it('отказ копилки с кодом — её словами, как везде (ANO-169)', () => {
        expect(writeFailure(refused(409, FUND_CLOSED, 'fund:Отпуск'))).toContain('«Отпуск» удалена');
    });

    it('те же слова, что в «Записать факт» и листе правки: одна фраза на один случай', () => {
        expect(read('../components/PlanFactSheet.tsx')).toContain(`'${WRITE_FAILED}'`);
        // Правка и корзина (срез 3 п. 16) — те же фразы из этого файла, а не свои копии.
        expect(read('../components/Fab.tsx')).toContain('setError(writeFailure(err))');
        expect(read('../components/journal/EventCard.tsx')).toMatch(/import \{ DELETE_FAILED, LOAD_FAILED, writeFailure \} from '..\/..\/lib\/writeFailure'/);
        expect(DELETE_FAILED).toBe('Не удалилось — попробуйте ещё раз');
    });
});

describe('фраза отказа удаления', () => {
    it('копилка, 409 — в ней лежат деньги: повтор не поможет, «попробуйте ещё раз» соврало бы', () => {
        expect(deleteFailure(refused(409), 'FUND')).toBe(FUND_HOLDS_MONEY);
        expect(FUND_HOLDS_MONEY).toBe('Не удалилось: в копилке лежат деньги');
    });

    it('копилка, обрыв связи — «Не удалилось — попробуйте ещё раз»', () => {
        expect(DELETE_FAILED).toBe('Не удалилось — попробуйте ещё раз');
        expect(deleteFailure(lost(), 'FUND')).toBe(DELETE_FAILED);
    });

    it('событие, 409 — это не деньги копилки: общая фраза', () => {
        expect(deleteFailure(refused(409), 'EVENT')).toBe(DELETE_FAILED);
    });

    it('из двух удалений называется отказавшее — в каком бы порядке оно ни стояло', async () => {
        const ok = () => Promise.resolve();
        const holds = () => Promise.reject(refused(409));
        expect(await deleteTogether([{ kind: 'EVENT', run: ok }, { kind: 'FUND', run: holds }])).toBe(FUND_HOLDS_MONEY);
        expect(await deleteTogether([{ kind: 'FUND', run: holds }, { kind: 'EVENT', run: ok }])).toBe(FUND_HOLDS_MONEY);
    });

    it('удалилось всё — фразы нет', async () => {
        const ok = () => Promise.resolve();
        expect(await deleteTogether([{ kind: 'EVENT', run: ok }, { kind: 'FUND', run: ok }])).toBeNull();
    });

    it('уже удалённое — не отказ: повтор после частичного удаления называет деньги, а не пропажу', async () => {
        const gone = () => Promise.reject(refused(404));
        const holds = () => Promise.reject(refused(409));
        expect(await deleteTogether([{ kind: 'EVENT', run: gone }, { kind: 'FUND', run: holds }])).toBe(FUND_HOLDS_MONEY);
        expect(await deleteTogether([{ kind: 'EVENT', run: gone }])).toBeNull();
    });
});

// ANO-198. На деньги в копилке экран отвечает не строкой, а вопросом: ответ «что с ними» и есть
// выход, повтор без него не поможет. Когда спрашивать, решает сервер (ANO-86) — копии правила
// «у копилки со счётом своих денег нет» на экране нет.
describe('отказ, на который отвечают вопросом «что с деньгами» (ANO-198)', () => {
    const ok = () => Promise.resolve();
    const holds = () => Promise.reject(refused(409));

    it('копилка, 409 — вопрос, в каком бы месте удаления она ни стояла', async () => {
        expect(asksWhereMoney(await deleteTogether([{ kind: 'FUND', run: holds }]))).toBe(true);
        expect(asksWhereMoney(await deleteTogether([{ kind: 'EVENT', run: ok }, { kind: 'FUND', run: holds }]))).toBe(true);
    });

    it('событие, 409, обрыв связи и успех — не вопрос', async () => {
        expect(asksWhereMoney(await deleteTogether([{ kind: 'EVENT', run: holds }]))).toBe(false);
        expect(asksWhereMoney(await deleteTogether([{ kind: 'FUND', run: () => Promise.reject(lost()) }]))).toBe(false);
        expect(asksWhereMoney(await deleteTogether([{ kind: 'FUND', run: ok }]))).toBe(false);
    });
});

describe('запись с ответом для экрана', () => {
    it('записалось — фразы нет', async () => {
        expect(await attempt(() => Promise.resolve('ok'))).toBeNull();
    });

    it('отказ — фраза записи', async () => {
        expect(await attempt(() => Promise.reject(lost()))).toBe(WRITE_FAILED);
    });
});

/** Текст инициализатора `const имя = …` — тело обработчика. */
function handlerBody(path: string, name: string): string {
    const src = read(path);
    const sf = ts.createSourceFile(path, src, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
    let body: string | null = null;
    const visit = (node: ts.Node): void => {
        if (ts.isVariableDeclaration(node) && ts.isIdentifier(node.name)
            && node.name.text === name && node.initializer) {
            body = node.initializer.getText(sf);
        }
        ts.forEachChild(node, visit);
    };
    visit(sf);
    if (body === null) throw new Error(`${path}: нет обработчика ${name}`);
    return body;
}

describe('фраза отказа «Отложить» с удалением созданного (ANO-210)', () => {
    // Сервер отвергает удаление созданного 409 по-английски: у плана — есть факты, у копилки —
    // лежат деньги. Повтор не поможет; поможет отложить без удаления.
    it('план, 409 — по нему уже есть факт; подсказка — без галочки', () => {
        expect(dismissFailure(refused(409), 'EVENT')).toBe(
            'Не отложилось: по созданному плану уже есть факт, и его не удалить. Без галочки — отложится, план останется.');
    });

    it('копилка, 409 — в ней лежат деньги; удалить её можно на «Целях» (ANO-198)', () => {
        // Сменой статуса сервер копилку с деньгами не удаляет — её удаляют на своём экране, где
        // спрашивают, что с деньгами. До ANO-198 такого экрана не было, и строка говорила «её не удалить».
        expect(dismissFailure(refused(409), 'FUND')).toBe(
            'Не отложилось: в созданной копилке лежат деньги. Без галочки — отложится, а копилку можно '
            + 'удалить на «Целях»: там спросят, что с ними.');
    });

    it('«Частями», 409 — слова про покупку частями, не про копилку (П1 спринта 9; правила 12, 13)', () => {
        // Копилка-кредит деньги принимает: «Отложить» на её карточке «Целей» и перевод из «+» вид цели не проверяют.
        expect(dismissFailure(refused(409), 'FUND', 'DISMISSED', 'CREDIT')).toBe(
            'Не отложилось: у созданной покупки частями лежат деньги. Без галочки — отложится, а покупку можно '
            + 'удалить на «Целях»: там спросят, что с ними.');
        expect(dismissFailure(refused(409), 'FUND', 'DISMISSED', 'CREDIT')).not.toMatch(/копилк/);
        // Копить — прежние слова
        expect(dismissFailure(refused(409), 'FUND', 'DISMISSED', 'SAVINGS')).toMatch(/в созданной копилке лежат деньги/);
    });

    it('обрыв связи — «Не записалось — попробуйте ещё раз»', () => {
        expect(dismissFailure(lost(), 'EVENT')).toBe(WRITE_FAILED);
        expect(dismissFailure(lost(), 'FUND')).toBe(WRITE_FAILED);
        expect(dismissFailure(lost(), 'FUND', 'DISMISSED', 'CREDIT')).toBe(WRITE_FAILED);
    });

    it('текст сервера на экран не идёт', () => {
        for (const kind of ['EVENT', 'FUND'] as const) {
            expect(dismissFailure(refused(409), kind)).not.toMatch(/[A-Za-z]/);
        }
    });
});

describe('фраза отказа «Вернуть в обсуждение» с удалением созданного (ANO-226)', () => {
    // Тот же отказ сервера, что и у «Отложить», — другое действие: «вернётся», а не «отложится».
    it('план, 409 — по нему уже есть факт; подсказка — без галочки', () => {
        expect(dismissFailure(refused(409), 'EVENT', 'OPEN')).toBe(
            'Не вернулось: по созданному плану уже есть факт, и его не удалить. Без галочки — вернётся, план останется.');
    });

    it('копилка, 409 — в ней лежат деньги; удалить её можно на «Целях»', () => {
        expect(dismissFailure(refused(409), 'FUND', 'OPEN')).toBe(
            'Не вернулось: в созданной копилке лежат деньги. Без галочки — вернётся, а копилку можно '
            + 'удалить на «Целях»: там спросят, что с ними.');
    });

    it('«Частями», 409 — про покупку частями', () => {
        expect(dismissFailure(refused(409), 'FUND', 'OPEN', 'CREDIT')).toBe(
            'Не вернулось: у созданной покупки частями лежат деньги. Без галочки — вернётся, а покупку можно '
            + 'удалить на «Целях»: там спросят, что с ними.');
    });

    it('обрыв связи — «Не записалось — попробуйте ещё раз»', () => {
        expect(dismissFailure(lost(), 'EVENT', 'OPEN')).toBe(WRITE_FAILED);
    });
});

describe('«Примерить покупку» не глотает отказ (ANO-141, сторож по исходнику)', () => {
    // Компонентных тестов во фронте нет, а вернуть `.catch(changed)` — правка в одну строку. С среза 6 записи — на
    // странице и в листе «Решить», «Что с капиталом» ушло (п. 18).
    const PAGE = '../pages/Wishlist.tsx';
    const DECIDE = '../components/tryon/DecideSheet.tsx';
    const DELETE = '../components/wishlist/DeleteWishlistDialog.tsx';
    const DISMISS = '../components/wishlist/DismissWishlistDialog.tsx';

    it.each([
        ['status', /attempt\(/, /setStatusErrors\(e => \(\{ \.\.\.e, \[w\.id\]: failure \}\)\)/],
        ['confirmRemove', /deleteTogether\(/, /setRemoveError\(failure\)/],
        ['confirmDismiss', /attempt\(/, /setDismissError\(failure\)/],
    ])('%s передаёт отказ на экран и на отказе не перечитывает', (name, write, shown) => {
        const body = handlerBody(PAGE, name);
        expect(body).toMatch(write);
        expect(body).toMatch(shown);
        expect(body.match(/afterWrite\(/g)).toHaveLength(1);
        expect(body).toMatch(/if \(failure\) \{[\s\S]*?return;\s*\}[\s\S]*afterWrite\(/);
    });

    it('«В план» в «Решить»: отказ — строкой в листе, лист не закрывается', () => {
        const body = handlerBody(DECIDE, 'fix');
        expect(body).toMatch(/catch \(e\) \{\s*setError\(writeFailure\(e\)\);\s*\}/);
        expect(body.indexOf('onFixed()')).toBeLessThan(body.indexOf('catch'));
        expect(read(DECIDE)).toMatch(/\{error && <p className="text-sf-label text-sf-error">\{error\}<\/p>\}/);
    });

    it('закрыть без записи перечитывает только после отказа или вопроса «что с деньгами» (ANO-198)', () => {
        expect(handlerBody(PAGE, 'closeDismiss')).toMatch(/if \(dismissError\) changed\(\)/);
        expect(handlerBody(PAGE, 'closeRemove')).toMatch(/if \(removeError \|\| removeAsksMoney\) changed\(\)/);
    });

    it('ни один обработчик не прячет отказ за перечитыванием', () => {
        const src = read(PAGE) + read(DECIDE);
        expect(src).not.toMatch(/\.catch\(\s*changed\s*\)/);
        expect(src).not.toMatch(/allSettled/);
    });

    it('отказ и занятость доходят до диалогов; отказ смены статуса — у строки', () => {
        const src = read(PAGE);
        expect(src).toMatch(/busy=\{removeBusy\} error=\{removeError\}/);
        expect(src).toMatch(/busy=\{dismissBusy\} error=\{dismissError\}/);
        expect(src.match(/\{statusErrors\[w\.id\] && <p className="text-sf-label text-sf-error">\{statusErrors\[w\.id\]\}<\/p>\}/g)).toHaveLength(3);
    });

    it('«Отложить» и «Вернуть в обсуждение» у хотелки с созданным сначала спрашивают, а не пишут (ANO-210, ANO-226)', () => {
        const body = handlerBody(PAGE, 'status');
        const ask = body.search(/if \(dismissQuestion\(w\)\) \{ setDismissError\(null\); setDismiss\(\{ item: w, to \}\); return; \}/);
        expect(ask, 'вопрос до записи').toBeGreaterThanOrEqual(0);
        expect(ask, 'вопрос раньше записи статуса').toBeLessThan(body.search(/attempt\(/));
        const confirm = handlerBody(PAGE, 'confirmDismiss');
        expect(confirm).toMatch(/changeStatus\(item, to, alsoArtifact\)/);
        expect(confirm).toMatch(/dismissFailure\(err, item\.convertedTo!\.kind, to, fundOf\(item\)\?\.purchaseType\)/);
        expect(read(PAGE)).toMatch(/to=\{dismiss\.to\}/);
    });

    it('диалог: вопрос по действию, строка и галочка — выключенная при каждом открытии (ANO-210, ANO-226)', () => {
        const src = read(DISMISS);
        expect(src).toMatch(/Отложить «\{item\.name\}»\?/);
        expect(src).toMatch(/Вернуть «\{item\.name\}» в обсуждение\?/);
        expect(src).toMatch(/\{to === 'OPEN' \? 'Вернуть' : 'Отложить'\}/);
        expect(src).toMatch(/\{question\.stays\}/);
        expect(src).toMatch(/\{question\.also\}/);
        expect(src).toMatch(/useState\(false\)/);
        expect(src).toMatch(/if \(open\) setAlsoArtifact\(false\)/);
    });

    it('диалоги показывают отказ и не отпускают, пока идёт запись: обе кнопки заняты', () => {
        for (const path of [DELETE, DISMISS]) {
            const src = read(path);
            expect(src, path).toMatch(/\{error\s*&&/);
            expect(src.match(/disabled=\{busy/g), path).toHaveLength(2);
            expect(src, path).toMatch(/!busy\s*&&\s*onClose\(\)/);
        }
    });
});
