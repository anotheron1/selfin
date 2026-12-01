import type { PocketResponse, UpcomingItem } from '../types/api';
import { fmtDayMonth, fmtDayShort, fmtRub as fmtC } from './format';
import { pocketResult, pocketState } from './gapMode';
import { ruPlural } from './plural';

/**
 * Расшифровка «почему столько» строками, которые читаются вслух (ANO-77, вариант В владельца
 * 25.09): слева подпись словами пользователя, справа сумма, под строкой серым — пояснение.
 *
 * Проверка A4 (5.09) провалилась на формуле: «чекпоинт» и «движение» из кода, скобки в каждой
 * строке, «Кармашек» читался как ещё одна статья, оговорки мешались с расчётом. Здесь строки
 * до итога объясняют число, итог назван по состоянию карточки, оговорки — отдельным блоком.
 *
 * Подписи собирает фронт, а не бэк: итог зависит от режима карточки, а он живёт здесь
 * (gapMode.ts). Подпись бэка — запасная, для типа строки, которого фронт ещё не знает.
 *
 * Спека: docs/superpowers/specs/2026-09-25-breakdown-readable-design.md
 */

export type BreakdownRowKind = 'item' | 'subtotal' | 'result' | 'caveat';

export interface BreakdownRow {
    kind: BreakdownRowKind;
    label: string;
    amount: string;
    note: string | null;
}

export interface BreakdownView {
    /** Из чего число — строки до итога, в порядке движка. */
    calc: BreakdownRow[];
    result: BreakdownRow;
    /** Кроме этого — в число не входит. */
    caveats: BreakdownRow[];
}

const NAMES_LIMIT = 4;

/** Строка расшифровки с копилками без счёта (Р10-А, ANO-212); тем же именем её зовёт справка. */
export const ENVELOPE_ROW = 'Уже в копилках';
/** Имена строк, которые «Сегодня» узнаёт и показывает по-своему (срез 2: «На картах», раскрытие броней, «Вернуть на кредитку»). */
export const BALANCE_ROW = 'На счёте';
export const OVERDUE_ROW = 'Брони с прошедшей датой';
export const CREDIT_ROW = 'Погасить кредитки';
/** Начало имени строки расходов: «Ещё уйдёт сегодня», «Ещё уйдёт до 24 ноября». */
export const PLANNED_ROW = 'Ещё уйдёт';
export const CONTRIB_ROW = 'Взносы в копилки';

/** Своё имя строки, если оно не пустое, иначе категория (ANO-101: пустое описание — не имя). */
const nameOf = (u: UpcomingItem): string | null => u.description?.trim() || u.categoryName?.trim() || null;

/**
 * Строки, которые движок сложил в «Ещё уйдёт до …»: впереди, до самого низкого остатка, без синтетики — у взносов
 * копилок своя строка. Их же называет подсказка у числа (срез 2, п. 12).
 */
export const plannedNames = (p: PocketResponse): string[] => p.upcoming
    .filter(u => !u.overdue && u.id != null && u.date <= p.minPoint.date)
    .map(nameOf).filter((n): n is string => n != null);

/** «Ипотека, Продукты ×4, Стрижка»: одинаковые вместе, больше четырёх разных — «и ещё N». */
export function listNames(names: string[]): string {
    const groups = new Map<string, number>();
    for (const n of names) groups.set(n, (groups.get(n) ?? 0) + 1);
    const entries = [...groups.entries()];
    const shown = entries.slice(0, NAMES_LIMIT).map(([n, count]) => (count > 1 ? `${n} ×${count}` : n));
    const rest = entries.slice(NAMES_LIMIT).reduce((sum, [, count]) => sum + count, 0);
    return rest > 0 ? `${shown.join(', ')} и ещё ${rest}` : shown.join(', ');
}

const payments = (n: number) => `${n} ${ruPlural(n, ['платёж', 'платежа', 'платежей'])}`;

/** Слагаемое со знаком: доход — с плюсом, чтобы его не прочли вычетом. */
const signed = (n: number) => (n > 0 ? `+${fmtC(n)}` : fmtC(n));

const row = (kind: BreakdownRowKind, label: string, amount: string, note: string | null): BreakdownRow =>
    ({ kind, label, amount, note });

export function buildBreakdownView(p: PocketResponse): BreakdownView {
    const { minPoint, buffer, checkpointDate } = p;
    const isToday = minPoint.date === p.trajectory[0]?.date;
    const day = fmtDayMonth(minPoint.date);
    const when = isToday ? 'сегодня' : day;
    const state = pocketState(p);
    // «Самый низкий остаток» и НЗ стоят в расчёте, только когда НЗ задан и нехватки нет. Без НЗ
    // самый низкий остаток и есть итог — отдельной строкой он повторил бы то же число.
    const nzInCalc = buffer > 0 && state !== 'gap';

    const calc: BreakdownRow[] = [];
    const caveats: BreakdownRow[] = [];
    let afterPocket = false;

    for (const l of p.breakdown) {
        switch (l.type) {
            case 'STARTING_BALANCE':
                calc.push(row('item', BALANCE_ROW, fmtC(l.amount), checkpointDate
                    ? `по сверке ${fmtDayMonth(checkpointDate)} и тому, что записано после`
                    : 'по записанным операциям — сверки ещё не было'));
                break;
            case 'ENVELOPE_FUNDS':
                calc.push(row('item', ENVELOPE_ROW, signed(l.amount), 'на карте, но отложены на цели'));
                break;
            case 'OVERDUE_RESERVE': {
                // Движок строит список «осталось потратить» из того же набора, что и эту сумму,
                // а сервис подставляет категории — своих имён у броней часто нет.
                const overdue = p.upcoming.filter(u => u.overdue);
                const names = overdue.map(nameOf).filter((n): n is string => n != null);
                const head = `${payments(overdue.length)} ещё без факта`;
                calc.push(row('item', OVERDUE_ROW, signed(l.amount),
                    names.length ? `${head}: ${listNames(names)}` : head));
                break;
            }
            case 'PLANNED_EXPENSES': {
                const names = plannedNames(p);
                calc.push(row('item', isToday ? `${PLANNED_ROW} сегодня` : `${PLANNED_ROW} до ${day}`, signed(l.amount),
                    names.length ? `по плану: ${listNames(names)}` : 'по плану'));
                break;
            }
            case 'SAVINGS_CONTRIBUTIONS': {
                const names = l.details.filter(d => d.trim());
                calc.push(row('item', CONTRIB_ROW, signed(l.amount), names.length ? listNames(names) : null));
                break;
            }
            case 'PLANNED_INCOME':
                calc.push(row('item', `Придёт до ${day}`, signed(l.amount), 'по плану'));
                break;
            case 'TRAJECTORY_MIN':
                if (nzInCalc) {
                    calc.push(row('subtotal', `Самый низкий остаток — ${when}`, fmtC(l.amount),
                        `столько останется ${when}, дальше по плану не ниже`));
                }
                break;
            case 'BUFFER':
                if (nzInCalc) {
                    calc.push(row('item', 'НЗ', signed(l.amount), 'не трогаем'));
                } else if (state === 'gap') {
                    // Нехватка считается от нуля (правило карточки); НЗ сверху — оговорка.
                    caveats.push(row('caveat', 'НЗ', fmtC(l.amount),
                        `при нехватке счёт от нуля; вместе с НЗ не хватает ${fmtC(-p.pocket)}`));
                }
                break;
            case 'POCKET':
                afterPocket = true;
                break;
            case 'UNPLANNED_FORECAST': {
                const until = p.minPointWithForecast ? ` до ${fmtDayMonth(p.minPointWithForecast.date)}` : '';
                const names = l.details.filter(d => d.trim());
                caveats.push(row('caveat', 'С обычными тратами', fmtC(l.amount),
                    `так обычно уходит${until}${names.length ? `: ${listNames(names)}` : ''}`));
                break;
            }
            case 'OVERDUE_RELEASED': {
                // Категорий у этих строк движок не видит: без своего имени — «ещё N платежей».
                const named = l.details.filter(d => d.trim());
                const unnamed = l.details.length - named.length;
                const list = named.length === 0 ? payments(unnamed)
                    : unnamed > 0 ? `${listNames(named)} и ещё ${payments(unnamed)}` : listNames(named);
                // Решение 73, п. 7: «сняла» читалось как «вычла»; бронь не держим, потому что остаток сверки её уже учёл.
                const from = checkpointDate ? fmtDayShort(checkpointDate) : null;
                const it = l.details.length > 1 ? 'их' : 'её';
                caveats.push(row('caveat', from ? `Не держим: были до ${from}` : 'Не держим: были до сверки', fmtC(l.amount),
                    `${list} — оплата не отмечена, но остаток ${from ? `от ${from}` : 'сверки'} ${it} уже учёл`));
                break;
            }
            case 'CREDIT_RESTORE':
                caveats.push(row('caveat', CREDIT_ROW, fmtC(l.amount),
                    'столько внести на кредитки, чтобы доступное дошло до «возвращаю до» в карте на «Деньгах»'));
                break;
            case 'WISHLIST_INFO':
                caveats.push(row('caveat', 'Хотелки', fmtC(l.amount), 'не входят, пока не зафиксированы с датой'));
                break;
            default: {
                // Незнакомый тип не пропадает: подпись и имена от бэка, место — по итогу.
                const names = l.details.filter(d => d.trim());
                const note = names.length ? names.join(', ') : null;
                if (afterPocket) caveats.push(row('caveat', l.label, fmtC(l.amount), note));
                else calc.push(row('item', l.label, signed(l.amount), note));
            }
        }
    }

    // ANO-99: слово справки (ANO-124), а не наше «самый узкий день».
    const narrowest = `самый низкий остаток — ${isToday ? `сегодня, ${day}` : day}`;
    // Итог словами — одно правило с шапкой примерки (pocketResult). При НЗ пояснения нет: самый
    // низкий остаток уже стоит строкой выше.
    const { label, amount } = pocketResult(p);
    const note = state === 'gap' || (state === 'ok' && buffer === 0) ? narrowest : null;
    const result = row('result', label, fmtC(amount), note);

    return { calc, result, caveats };
}
