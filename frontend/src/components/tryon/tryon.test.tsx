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
});

describe('скорость «Решить» и примерки (ANO-111, сторож по исходнику)', () => {
    it('ответ бэка — после паузы 200 мс, опоздавший не применяется', () => {
        const decide = read('./DecideSheet.tsx');
        expect(decide).toMatch(/const n = \+\+seq\.current;/);
        expect(decide).toMatch(/if \(n === seq\.current\) setResp\(/);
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
        expect(decide).toMatch(/const canFix = amount > 0 && \(way === 'SAVE' \? months >= 1 && months <= 60 : !!date\)/);
        expect(decide).toMatch(/disabled=\{!canFix \|\| busy\}/);
        expect(read('../../pages/Wishlist.tsx')).not.toMatch(/convertWishlistItem|setEventWishlistParams/);
    });
});
