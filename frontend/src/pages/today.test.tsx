import { describe, expect, it } from 'vitest';
import { readdirSync, readFileSync } from 'node:fs';

/**
 * Сторож по исходнику «Сегодня» (срез 2, задача 1.9). Компонент экрана читает сеть, и статический рендер видит
 * только «Загрузка…»; а вернуть справку, «Примерить» или список строк — правка в одну строку.
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const today = read('./Today.tsx');
const parts = readdirSync(new URL('../components/today/', import.meta.url))
    .filter(f => f.endsWith('.tsx') && !f.includes('.test.'))
    .map(f => [f, read(`../components/today/${f}`)] as const);
const all = [['Today.tsx', today] as const, ...parts];

describe('«Сегодня» — только то, что решено (решения 28, 32, 35; ANO-189)', () => {
    it('справки нет: ни HelpDialog, ни «Как это считается» — подача на самом экране', () => {
        for (const [f, src] of all) {
            expect(src, f).not.toContain('HelpDialog');
            expect(src, f).not.toContain('Как это считается');
        }
    });

    it('«Примерить» — только в «Целях»', () => {
        for (const [f, src] of all) expect(src, f).not.toContain('Примерить');
    });

    it('списков плана и записей нет: строки впереди — в «Журнале», запись — «+»; прежних блоков нет', () => {
        expect(today).not.toMatch(/fetchEvents|UpcomingList|PocketTrajectoryChart|PocketCard|todayEvents/);
        expect(today).not.toContain('Добавь первую трату');
    });

    it('без вердиктов (ANO-119, правило 12)', () => {
        const verdicts = ['Не выполнено', 'Перерасход', 'Не запланировано', 'В процессе', 'Выполнено'];
        for (const [f, src] of all) for (const w of verdicts) expect(src, `${f}: ${w}`).not.toContain(w);
    });

    it('«Прогноза конца дня» нет (Р6, ANO-216)', () => {
        for (const [f, src] of all) expect(src, f).not.toContain('Прогноз конца дня');
    });

    it('без красного и «!» у разрыва: цвет не приговор (правило 12)', () => {
        for (const [f, src] of all) {
            expect(src, f).not.toMatch(/danger|destructive|AlertTriangle|Кассовый разрыв!/);
        }
    });
});

describe('«Не было» у брони с прошедшей датой (решение 73, п. 6)', () => {
    it('снимает только этот платёж — как «Пропустить» в карточке, с занятостью кружка', () => {
        const skip = today.slice(today.indexOf('const skipOverdue'), today.indexOf('const profile'));
        expect(skip).toContain("closeOverdue(id, () => deleteEvent(id, 'THIS'),");
        const close = today.slice(today.indexOf('const closeOverdue'), today.indexOf('const markPaid'));
        expect(close).toContain('if (!guard.begin(id)) return;');
        expect(close).toMatch(/guard\.wrote\(id\);.*load\(\);/);
        expect(today).toContain('onSkip: skipOverdue');
    });

    it('бронь, оплаченную частью, сервер не снимает (409) — экран говорит, что делать, а не «попробуй ещё раз»', () => {
        const skip = today.slice(today.indexOf('const skipOverdue'), today.indexOf('const profile'));
        expect(skip).toMatch(/err instanceof ApiError && err\.status === 409\s*\? 'К этой брони уже есть запись — поправь её сумму в журнале'/);
    });
});

describe('срок, остаток к концу срока и быстрый переход между сроками', () => {
    it('рядом с прогнозом показывает «По плану на …» и срок без повтора через buildHorizonSummary', () => {
        expect(today).toContain('buildHorizonSummary(data)');
        expect(today).toContain('data-horizon-summary');
        expect(today).toContain('data-horizon-date');
        expect(today).toContain('data-horizon-balance');
    });

    it('при быстром переключении сроков и ошибке использует createTodayPeriodLoader и не показывает старый срок под новым чипом', () => {
        expect(today).toContain('createTodayPeriodLoader(');
        expect(today).toContain('loader.select(');
        expect(today).toContain('loader.reload()');
        expect(today).toContain("reads.start('watchdog')");
        expect(today).toContain("reads.isLatest('watchdog', watchdogReq)");
    });

    it('вариант В для 3/6 мес: короткие сроки не тронуты, для MONTHS по умолчанию «По месяцам» с доступом к пейзажу и клеткам', () => {
        expect(today).toContain("const isLongPeriod = period.startsWith('MONTHS');");
        expect(today).toContain("const view: View = manualView ?? (isLongPeriod ? 'months' : 'land');");
        expect(today).toContain("const daySheetData = view === 'months' ? { ...data, trajectory: termTrajectory(data) } : data;");
        expect(today).toContain('<LongHorizonChart data={data} size="wide" model={wideLongModel!}');
        expect(today).toContain('<LongHorizonChart data={data} size="narrow" model={narrowLongModel!}');
        expect(today).toContain('<DaySheet data={daySheetData} date={selected} size="wide" floating');
        expect(today).toContain('<LongHorizonMonths');
        expect(today).toContain('<Landscape');
        expect(today).toContain('<Cells');
        expect(today).toContain('По месяцам');
        expect(today).toContain('Пейзажем');
        expect(today).toContain('Клетками по дням');
    });
});
