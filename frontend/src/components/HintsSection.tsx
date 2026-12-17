import { useEffect, useState } from 'react';
import { loadHints, saveHints, switchHints } from '../lib/hints';
import type { HintsSettings } from '../types/api';

/** Строка с переключателем; `settings` null — ещё не пришли, нажать нельзя. Включил — закрытые показываются снова. */
export function HintsRow({ settings, onChange }: { settings: HintsSettings | null; onChange: (next: HintsSettings) => void }) {
    return (
        <label className="flex min-h-[44px] cursor-pointer select-none items-center justify-between gap-3 has-[:disabled]:cursor-default">
            <span className="text-sf-body">Подсказки</span>
            <input type="checkbox" role="switch" className="peer sr-only" checked={settings != null && !settings.off}
                disabled={settings == null} onChange={e => settings && onChange(switchHints(settings, e.target.checked))} />
            <span aria-hidden="true"
                className="relative h-6 w-10 shrink-0 rounded-full bg-sf-chip-press transition-colors after:absolute after:left-0.5 after:top-0.5 after:h-5 after:w-5 after:rounded-full after:bg-white after:transition-transform peer-checked:bg-sf-accent peer-checked:after:translate-x-4 peer-focus-visible:ring-2 peer-focus-visible:ring-sf-accent peer-disabled:opacity-40" />
        </label>
    );
}

/**
 * Выключатель подсказок первого дня (срез 2, п. 12; ANO-252) — сюда ведёт профиль. Хранится на сервере, как и
 * закрытые крестиком: телефон и компьютер видят одно. Плашка — у «Настроек», общая с темой (П7).
 * Ручка — белая в обеих темах, как у системного переключателя.
 */
export default function HintsSection() {
    const [hints, setHints] = useState<HintsSettings | null>(null);
    useEffect(() => { loadHints().then(setHints).catch(() => setHints(null)); }, []);
    const change = (next: HintsSettings) => { setHints(next); saveHints(next); };
    return <HintsRow settings={hints} onChange={change} />;
}
