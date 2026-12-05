import { describe, expect, it } from 'vitest';
import {
    buildAgeHint,
    buildBreakHint,
    checkpointAgeDays,
} from './reanchor';

const TODAY = '2026-07-18';

describe('checkpointAgeDays', () => {
    it('дни между якорем и сегодня', () => {
        expect(checkpointAgeDays('2026-07-06', TODAY)).toBe(12);
        expect(checkpointAgeDays(TODAY, TODAY)).toBe(0);
    });
    it('без якоря — null', () => {
        expect(checkpointAgeDays(null, TODAY)).toBeNull();
    });
});

describe('buildAgeHint', () => {
    it('свежий якорь (≤30 дн.) — без напоминалки', () => {
        expect(buildAgeHint('2026-07-01', TODAY)).toBeNull();
        expect(buildAgeHint('2026-06-18', TODAY)).toBeNull(); // ровно 30
    });
    it('старый якорь — возраст в строке', () => {
        expect(buildAgeHint('2026-05-12', TODAY)).toBe('остаток обновлялся 67 дн. назад');
    });
    it('якоря не было — онбординг-подсказка', () => {
        expect(buildAgeHint(null, TODAY)).toBe('остаток ещё не якорился — тапни, чтобы задать');
    });
});

describe('buildBreakHint (ANO-102)', () => {
    it('прошлый визит больше недели назад — дни без записей и предложение обновить остаток', () => {
        // Дни между визитами, а не «после визита»: запись сегодня не делает строку неправдой (ревью Codex на #187).
        expect(buildBreakHint('2026-07-10', '2026-07-01', TODAY)).toBe('С 11 по 17 июля записей нет — обновить остаток?');
    });
    it('перерыв через границу месяца — названы оба месяца', () => {
        expect(buildBreakHint('2026-06-28', '2026-06-01', TODAY)).toBe('С 29 июня по 17 июля записей нет — обновить остаток?');
    });
    it('неделя и меньше — строки нет', () => {
        expect(buildBreakHint('2026-07-11', '2026-07-01', TODAY)).toBeNull(); // ровно 7
        expect(buildBreakHint('2026-07-17', null, TODAY)).toBeNull();
    });
    it('первый визит — строки нет', () => {
        expect(buildBreakHint(null, '2026-07-01', TODAY)).toBeNull();
    });
    it('остаток сверен сегодня — строки нет: предложение исполнено', () => {
        expect(buildBreakHint('2026-07-01', TODAY, TODAY)).toBeNull();
    });
    it('сверка — по дню прошлого визита, а не по местной дате: западнее Москвы вечером сервер уже завтра', () => {
        // Шторка пишет местную дату, сервер считает по Москве (ревью Codex на #187).
        expect(buildBreakHint('2026-07-01', '2026-07-17', TODAY)).toBeNull();
    });
    it('сверка в день прошлого визита строку не гасит: остаток устарел на весь перерыв', () => {
        expect(buildBreakHint('2026-07-01', '2026-07-01', TODAY)).toBe('С 2 по 17 июля записей нет — обновить остаток?');
    });
});
