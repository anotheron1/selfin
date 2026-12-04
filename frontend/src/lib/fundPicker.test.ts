import { describe, expect, it } from 'vitest';
import type { Account, TargetFund } from '../types/api';
import { autoFundId, fundCanExpand, fundOptionMeta, fundTriggerText } from './fundPicker';

const fund = (id: string, over: Partial<TargetFund> = {}): TargetFund => ({
    id, name: id, targetAmount: null, currentBalance: 0, accountId: null, status: 'FUNDING',
    priority: 100, targetDate: null, estimatedCompletionDate: null, purchaseType: 'SAVINGS',
    creditRate: null, creditTermMonths: null, wishlistStatus: null, reserve: false, ...over,
});
const sp = (s: string) => s.replace(/\u00a0/g, ' ');

describe('autoFundId', () => {
    it('единственная доступная копилка выбирается сама, если ничего не выбрано', () => {
        expect(autoFundId([fund('f1')], undefined)).toBe('f1');
    });

    it('при нескольких копилках или пустом списке выбор не навязывается', () => {
        expect(autoFundId([], undefined)).toBeUndefined();
        expect(autoFundId([fund('f1'), fund('f2')], undefined)).toBeUndefined();
    });

    it('уже выбранная копилка (предустановка или правка) сохраняется', () => {
        expect(autoFundId([fund('f1'), fund('f2')], 'f2')).toBe('f2');
        expect(autoFundId([fund('f1')], 'reached')).toBe('reached');
    });
});

describe('fundTriggerText и fundCanExpand', () => {
    const f1 = fund('f1', { name: 'Отпуск' });
    const f2 = fund('f2', { name: 'Ремонт' });

    it('пока грузится — «Загрузка…» и не раскрывается', () => {
        expect(fundTriggerText({ loaded: false, choices: [], selected: undefined }))
            .toEqual({ text: 'Загрузка…', placeholder: true });
        expect(fundCanExpand(false, [f1, f2], undefined)).toBe(false);
    });

    it('нет доступных копилок — понятная подпись и не раскрывается', () => {
        expect(fundTriggerText({ loaded: true, choices: [], selected: undefined }))
            .toEqual({ text: 'Нет доступных копилок', placeholder: true });
        expect(fundCanExpand(true, [], undefined)).toBe(false);
    });

    it('одна копилка и уже выбрана — её имя, список раскрывать незачем', () => {
        expect(fundTriggerText({ loaded: true, choices: [f1], selected: f1 }))
            .toEqual({ text: 'Отпуск', placeholder: false });
        expect(fundCanExpand(true, [f1], f1)).toBe(false);
    });

    it('несколько копилок — без выбора «Выбери копилку», с выбором имя; раскрывается в обоих случаях', () => {
        expect(fundTriggerText({ loaded: true, choices: [f1, f2], selected: undefined }))
            .toEqual({ text: 'Выбери копилку', placeholder: true });
        expect(fundTriggerText({ loaded: true, choices: [f1, f2], selected: f2 }))
            .toEqual({ text: 'Ремонт', placeholder: false });
        expect(fundCanExpand(true, [f1, f2], undefined)).toBe(true);
        expect(fundCanExpand(true, [f1, f2], f2)).toBe(true);
    });
});

describe('fundOptionMeta', () => {
    const acc = (id: string, name: string) => ({ id, name }) as Account;

    it('копилка на счёте с целью — имя счёта и «сколько из цели»', () => {
        expect(sp(fundOptionMeta(fund('f', { accountId: 'a1', currentBalance: 16000, targetAmount: 64000 }), [acc('a1', 'Вклад')])))
            .toBe('Вклад · 16 000 из 64 000 ₽');
    });

    it('конверт без счёта — прогресс, а без цели — только ненулевой остаток', () => {
        expect(sp(fundOptionMeta(fund('f', { currentBalance: 12000, targetAmount: 150000 }), [])))
            .toBe('12 000 из 150 000 ₽');
        expect(sp(fundOptionMeta(fund('f', { currentBalance: 5000 }), [])))
            .toBe('5 000 ₽');
    });

    it('пустая копилка без цели — без лишнего «0 ₽»; на счёте — только имя счёта', () => {
        expect(fundOptionMeta(fund('f'), [])).toBe('');
        expect(fundOptionMeta(fund('f', { accountId: 'a1' }), [acc('a1', 'Накопительный')])).toBe('Накопительный');
    });
});

