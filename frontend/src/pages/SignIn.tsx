import { useState } from 'react';
import { giveConsent, SIGN_IN_ON_STAND, SIGN_IN_WITH_TELEGRAM } from '../api/client';
import { Button, Mark } from '@/ds';
import { isOwnMachine } from '../lib/stand';

/**
 * Свой экран входа (ANO-152): на него уводит 401. «Войти через Telegram» ведёт на наш сервер с подсказкой
 * провайдера — Keycloak сразу уводит к подтверждению в Telegram, своей страницы не показывает. Яндекс ID и
 * VK ID — позже, кнопки неактивны.
 *
 * Согласие (ANO-196): без галочки кнопка неактивна — без красных надписей (правило 12). Галочка уходит на сервер до
 * Keycloak, и только с ней сервер пускает дальше. Ставится при каждом входе: до входа сервер не знает, кто пришёл.
 * Сюда же уводит 403 «нужно согласие» — вошедшему, которого сервер ещё не завёл.
 *
 * Стенд (спека 2026-11-10-stand-sign-in-design.md): с адреса этой машины экран показывает ещё «Войти без Telegram» — тот
 * же путь с галочкой, но без подсказки провайдера: страница Keycloak с формой имени и пароля и регистрацией. На сервере
 * кнопки нет — его экран открыт с публичного имени.
 */
export default function SignIn() {
    const [agreed, setAgreed] = useState(false);
    const [busy, setBusy] = useState(false);
    const [failed, setFailed] = useState(false);
    const stand = isOwnMachine(globalThis.location?.hostname ?? '');

    const signIn = async (to: string) => {
        setBusy(true);
        setFailed(false);
        try {
            await giveConsent();
            window.location.assign(to);
        } catch {
            setFailed(true);
            setBusy(false);
        }
    };

    return (
        <div className="flex min-h-dvh flex-col items-center justify-center gap-7 bg-sf-page px-6 font-sf text-sf-ink">
            <h1><Mark size={36} withName className="text-[26px]" /></h1>
            <div className="flex w-full max-w-xs flex-col gap-3">
                <label className="flex cursor-pointer items-start gap-2.5 text-sf-body">
                    <input type="checkbox" className="mt-px size-[18px] shrink-0 accent-[var(--sf-accent)]" checked={agreed}
                           onChange={e => setAgreed(e.target.checked)} />
                    <span>
                        Согласен на{' '}
                        <a href="/consent" target="_blank" rel="noopener" className="underline underline-offset-2">обработку персональных данных</a>
                    </span>
                </label>
                <Button className="w-full" disabled={!agreed || busy} onClick={() => signIn(SIGN_IN_WITH_TELEGRAM)}>Войти через Telegram</Button>
                <Button variant="outline" className="w-full" disabled>Яндекс ID — скоро</Button>
                <Button variant="outline" className="w-full" disabled>VK ID — скоро</Button>
                {stand && (
                    <>
                        <Button variant="outline" className="w-full" disabled={!agreed || busy} onClick={() => signIn(SIGN_IN_ON_STAND)}>Войти без Telegram</Button>
                        <p className="text-center text-sf-note text-sf-muted">Только на стенде: тестовый человек или регистрация нового.</p>
                    </>
                )}
                {failed && <p className="text-center text-sf-note text-sf-muted">Не получилось — обновите страницу и попробуйте ещё раз.</p>}
            </div>
            <p className="max-w-xs text-center text-sf-note text-sf-muted">
                Из Telegram Selfin сохранит только имя и ник. Телефон не получит.{' '}
                <a href="/privacy" target="_blank" rel="noopener" className="underline underline-offset-2">Политика обработки данных</a>
            </p>
        </div>
    );
}
