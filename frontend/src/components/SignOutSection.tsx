import { useEffect, useState } from 'react';
import { fetchMe } from '../api';
import { signOut } from '../api/client';
import { Button } from '@/ds';

/**
 * Кто вошёл и выход — внизу «Настроек» (ANO-152; решение владельца 15.10 — навигацию не трогаем).
 * Выход гасит и наш сеанс, и сеанс Keycloak — иначе «Войти» впустит снова без подтверждения в Telegram.
 */
export default function SignOutSection() {
    const [name, setName] = useState<string | null>(null);
    const [failed, setFailed] = useState(false);

    // Имя — подпись, не данные: не пришло — строки нет, а «Выйти» работает и без неё.
    useEffect(() => { fetchMe().then(me => setName(me.name)).catch(() => setName(null)); }, []);

    const leave = () => {
        setFailed(false);
        signOut().catch(() => setFailed(true));
    };

    return (
        <section className="flex flex-col items-start gap-2.5">
            <h2 className="text-sf-button font-semibold">Вход</h2>
            {name && <p className="text-sf-body">Вы вошли как {name}</p>}
            {/* Политика — и после входа (ANO-196): в ней — что хранится и как удалить учётную запись. */}
            <p className="text-sf-note text-sf-muted">
                <a href="/privacy" target="_blank" rel="noopener" className="underline">Политика обработки данных</a>
                {' '}— что хранится и как удалить учётную запись
            </p>
            <Button variant="outline" size="m" onClick={leave}>Выйти</Button>
            {failed && <p className="text-sf-label text-sf-error">Не получилось выйти. Попробуйте ещё раз.</p>}
        </section>
    );
}
