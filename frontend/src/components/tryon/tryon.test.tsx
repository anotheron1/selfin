import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { renderToStaticMarkup } from 'react-dom/server';
import ZoneSlider from './ZoneSlider';
import TryOnChart from './TryOnChart';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

describe('ползунок с зонами (срез 6, п. 13; S6-PD2)', () => {
    const slider = (value: number, fit: [number, number] | null, empty = false) => renderToStaticMarkup(
        <ZoneSlider label="Сколько" min={0} max={60_000} value={value} empty={empty} fit={fit} valueText="" onChange={() => {}} />);

    it('ручка в зоне — «влезает», за порогом — на песке; одна дорожка, под ней настоящий range', () => {
        expect(slider(30_000, [0, 38_000])).toContain('data-zone="fit"');
        expect(slider(45_000, [0, 38_000])).toContain('data-zone="sand"');
        expect(slider(38_000, [0, 38_000])).toContain('data-zone="fit"');   // на границе — влезает
        expect(slider(45_000, [0, 38_000])).toMatch(/type="range"/);
        expect(slider(45_000, [0, 38_000])).toContain('var(--sf-land-mid)');
        expect(slider(45_000, [0, 38_000])).toContain('var(--sf-kind-ozh-bg)');
    });

    it('«Когда» без даты — ручки нет, пока не тронули', () => {
        const html = slider(-1, null, true);
        expect(html).not.toContain('border-sf-accent');
        expect(html).not.toContain('data-zone');
    });
});

describe('график по дням (пп. 10, 13)', () => {
    it('ниже нуля — песком, без красного (правило 12); «как сейчас» пунктиром', () => {
        const html = renderToStaticMarkup(<TryOnChart dates={['2026-11-20', '2026-11-21', '2026-11-22']} base={[10, 20, 30]}
            fit={[10, -5, 0]} label="Остаток" />);
        expect(html).toContain('var(--sf-kind-ozh-bg)');
        expect(html).toContain('0 ₽');
        expect(html).toContain('stroke-dasharray="4 4"');
        expect(html).not.toMatch(/#ef4444|danger/);
    });

    it('метки одного дня — одной подписью под графиком, не текстом поверх друг друга (стенд, 390)', () => {
        const html = renderToStaticMarkup(<TryOnChart dates={['2026-11-20', '2026-11-21', '2026-11-22']} base={null}
            fit={[10, 5, 0]} label="Остаток" marks={[{ date: '2026-11-21', name: 'Рюкзак' }, { date: '2026-11-21', name: 'Велокресло' },
                { date: '2026-11-22', name: 'Ноутбук' }]} />);
        expect(html.replace(/ /g, ' ')).toContain('Рюкзак и ещё 1 · 21 нояб.');
        expect(html.replace(/ /g, ' ')).toContain('Ноутбук · 22 нояб.');
        expect(html).not.toContain('Велокресло');
        expect(html).not.toMatch(/<text[^>]*>[^<]*Рюкзак/);
        expect(html.match(/stroke-dasharray="2 3"/g)).toHaveLength(2);
    });
});

describe('скорость «Решить» и примерки (ANO-111, сторож по исходнику)', () => {
    it('ответ бэка — после паузы 200 мс, опоздавший не применяется', () => {
        const decide = read('./DecideSheet.tsx');
        expect(decide).toMatch(/const n = \+\+seq\.current;/);
        expect(decide).toMatch(/if \(n === seq\.current\) \{ setResp\(/);
        expect(decide).toMatch(/\}, 200\);/);
        const page = read('../../pages/Wishlist.tsx');
        expect(page).toMatch(/if \(n !== seq\.current\) return;\s*setResp\(r\);/);
        expect(page).toMatch(/\}, 200\);/);
    });

    it('ручка, строка, итог и график — сразу, счётом на фронте; дельта «Копить» и «Частями» — только того же способа и срока', () => {
        const decide = read('./DecideSheet.tsx');
        expect(decide).toMatch(/const v = decide\(\{/);
        expect(decide).toMatch(/resp && resp\.key === key && own && resp\.amount > 0/);
        expect(decide).toMatch(/fit=\{shown\.map\(i => v\.balances\[i\]\)\}/);
    });

    it('«В план» — одна запись `fix` со способом (ANO-109, ANO-38); без даты «Разом» и «Частями» не нажимается (ANO-110)', () => {
        const decide = read('./DecideSheet.tsx');
        expect(decide).toMatch(/await fixSandboxItem\(item\.ref\.id, \{[\s\S]*?method: way,/);
        expect(decide).toMatch(/const canFix = amount > 0 && \(way === 'SAVE' \? months >= 1 && months <= 60 : !!date && typedDate == null\)/);
        expect(decide).toMatch(/disabled=\{!canFix \|\| busy\}/);
        expect(read('../../pages/Wishlist.tsx')).not.toMatch(/convertWishlistItem|setEventWishlistParams/);
    });
});

describe('строки «Решить» после даты (стенд: «первый платёж — 10 янв..»)', () => {
    it('дата с точкой сокращения в конце фразы — без второй точки', () => {
        const decide = read('./DecideSheet.tsx');
        expect(decide).not.toMatch(/\$\{fmtDayShort\([^)]*\)\}\./);
        expect(decide).not.toMatch(/\$\{saveText\([^)]*\)\}\./);
    });
});

describe('1440 (Т32): «Примерить покупку» — две колонки на всю ширину', () => {
    it('узкой колонки max-w-2xl у «Примерить покупку» нет — как у «Целей» и «На годы вперёд»', () => {
        expect(read('../../App.tsx')).toMatch(/\[[^\]]*'\/wishlist'[^\]]*\]\.includes\(path\) \? undefined : 'max-w-2xl mx-auto'/);
    });
});

describe('«Решить» после ревью (сторож по исходнику)', () => {
    const decide = read('./DecideSheet.tsx');
    it('«Копить» и «Частями» без ответа бэка не «влезают» даром: зон нет, строка — «Считаю…» или «Не посчиталось»', () => {
        expect(decide).toMatch(/const known = way === 'ONCE' \|\| resp\?\.key === key;/);
        expect(decide).toMatch(/fit=\{known \? \[0, v\.max \?\? sliderMax\] : null\}/);
        expect(decide).toContain('Считаю…');
        expect(decide).toMatch(/\.catch\(\(\) => \{ if \(n === seq\.current\) setFailed\(key\); \}\)/);
    });
    it('срок «Копить» с даты хотелки — не больше 60: иначе «В план» молча выключена', () => {
        expect(decide).toMatch(/Math\.min\(60, /);
    });
    it('открытие листа черновик не переписывает — только действие на листе', () => {
        expect(decide).toMatch(/if \(mineJson !== opened\.current\) touched\.current = true;/);
        expect(decide).toMatch(/if \(tried && mineJson && touched\.current\) onParams\(/);
    });
    it('чип срока гасит «своё»', () => {
        expect(decide).toMatch(/else \{ setRaw\(''\); onChange\(Number\(v\)\); \}/);
    });
});

describe('«Когда» чипами (S6-PD; П1 спринта 9, сторож по исходнику)', () => {
    const decide = read('./DecideSheet.tsx');
    it('день зарплаты — из того же ответа, что срок «До дохода» на «Сегодня»: `/pocket` без срока; сбой — чипа нет', () => {
        expect(decide).toMatch(/fetchPocket\(\)\.then\(p => setPayday\(paydayOf\(p, tomorrow\)\)\)\.catch\(\(\) => setPayday\(null\)\)/);
    });
    it('чипы ставят ту же дату, что ползунок: ручка, зоны и строка под ним — от неё', () => {
        expect(decide).toMatch(/value=\{whenChip\(date, tomorrow, payday, exact\)\} options=\{whenOptions\(payday\)\}/);
        expect(decide).toMatch(/setExact\(c === 'DATE'\);/);
        expect(decide).toMatch(/\{exact && \(\s*<input type="date"/);
        expect(decide).toMatch(/if \(c === 'NOW'\) setDate\(tomorrow\);/);
        expect(decide).toMatch(/else if \(c === 'PAYDAY' && payday\) setDate\(payday\);/);
        expect(decide).toMatch(/value=\{date \? dayIndex\(date\) : -1\}/);
        expect(decide).toMatch(/whenText\(v, date, amount, end, tomorrow, last\)/);
    });
    it('«дата» — ввод даты в пределах ползунка: с завтра до полугода', () => {
        expect(decide).toMatch(/<input type="date"[^>]*min=\{tomorrow\} max=\{last\}/);
        expect(decide).toMatch(/const ok = dateFits\(d, date, tomorrow, last\); setLeftDate\(false\); setTypedDate\(ok \? null : d\); if \(ok\) setDate\(d\);/);
    });
    it('год с клавиатуры набирается: недодатая дата держится в поле, а не стирается датой листа (ревью)', () => {
        expect(decide).toMatch(/value=\{typedDate \?\? date\}/);
        expect(decide).toMatch(/onBlur=\{\(\) => \{ if \(typedDate && dateFull\(typedDate\)\) setLeftDate\(true\); else setTypedDate\(null\); \}\}/);
    });
    it('полная дата вне срока остаётся в поле с пределами рядом, а не уступает молча прежней (ревью Gemini)', () => {
        expect(decide).toMatch(/const badDate = typedDate != null && leftDate;/);   // до потери фокуса не мигает
        expect(decide).toMatch(/aria-invalid=\{badDate \|\| undefined\}/);
        expect(decide).toMatch(/badDate && 'shadow-\[inset_0_0_0_2px_var\(--sf-error\)\]'/);
        expect(decide).toMatch(/\{badDate && <span[^>]*>\{whenLimits\(today, tomorrow, last\)\}<\/span>\}/);
    });
    it('с ней «Выбери, когда» не показывается — ни под ползунком, ни под «В план»', () => {
        expect(decide).toMatch(/\{!date \? \(badDate \? '' : 'Выбери, когда — без даты в план не записать\.'\)/);
        expect(decide).toMatch(/\{!canFix && way !== 'SAVE' && !date && !badDate &&/);
    });
    it('чип и ползунок сбрасывают набранное', () => {
        expect(decide).toMatch(/onChange=\{c => \{ setTypedDate\(null\); setExact\(c === 'DATE'\);/);
        expect(decide).toMatch(/onChange=\{n => \{ setTypedDate\(null\); setDate\(addDays\(tomorrow, n\)\); \}\}/);
    });
    it('«Когда» — у «Разом» и «Частями», у «Копить» нет; зоны — только у «Разом»', () => {
        expect(decide).toMatch(/\{way !== 'SAVE' && \(/);
        expect(decide).toMatch(/fit=\{way === 'ONCE' && date && v\.firstDay \?/);
    });
});
