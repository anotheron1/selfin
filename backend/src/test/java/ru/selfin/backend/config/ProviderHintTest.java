package ru.selfin.backend.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * State нашего входа — 22 знака (спека docs/superpowers/specs/2026-12-22-telegram-state-length-design.md).
 *
 * <p>Откуда числа. Telegram отвечает «state too long» на state длиннее 256 знаков (замер 22.12: 256 проходит, 257 — нет).
 * Keycloak кладёт в state, который уходит в Telegram, наш state и адрес возврата бэка; со state Spring по умолчанию
 * (32 байта — 44 знака) вход падал, как только публичный адрес бэка до {@code /login/…} длиннее 32 знаков.
 * 16 случайных байт — 22 знака base64url без «=»: адрес бэка до {@code /login} — до 54 знаков вместо 32, а угадать
 * state по-прежнему нельзя.
 */
class ProviderHintTest {

    private final SecurityConfig.ProviderHint hint = new SecurityConfig.ProviderHint(new InMemoryClientRegistrationRepository(
            ClientRegistration.withRegistrationId("keycloak")
                    .clientId("selfin")
                    .clientSecret("secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .authorizationUri("http://keycloak/realms/selfin/protocol/openid-connect/auth")
                    .tokenUri("http://keycloak/realms/selfin/protocol/openid-connect/token")
                    .scope("openid")
                    .build()));

    @Test
    @DisplayName("state — 22 знака base64url и с подсказкой Telegram, и без неё: Telegram не принимает state длиннее 256")
    void stateIsShort() {
        OAuth2AuthorizationRequest telegram = signIn("telegram");
        assertThat(telegram.getState()).matches("[A-Za-z0-9_-]{22}");
        // В Keycloak уходит готовый адрес, а не поле: state в нём — тот же короткий.
        assertThat(telegram.getAuthorizationRequestUri()).containsPattern("[?&]state=" + telegram.getState() + "(&|$)");
        assertThat(signIn(null).getState()).matches("[A-Za-z0-9_-]{22}");
        assertThat(hint.resolve(request(null), "keycloak").getState()).matches("[A-Za-z0-9_-]{22}");
    }

    @Test
    @DisplayName("state каждый раз новый: он защищает возврат из Keycloak от подделки")
    void stateIsRandom() {
        assertThat(signIn("telegram").getState()).isNotEqualTo(signIn("telegram").getState());
    }

    @Test
    @DisplayName("короткий state не теряет подсказку Telegram (ANO-152)")
    void hintSurvives() {
        assertThat(signIn("telegram").getAdditionalParameters()).containsEntry("kc_idp_hint", "telegram");
    }

    private OAuth2AuthorizationRequest signIn(String provider) {
        return hint.resolve(request(provider));
    }

    private static MockHttpServletRequest request(String provider) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorization/keycloak");
        if (provider != null) request.setParameter("provider", provider);
        return request;
    }
}
