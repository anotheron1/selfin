package ru.selfin.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OAuthRegistrationTest {
    private static final String CLOUD = "https://client.example/mcp/return";

    @Test
    void buildsPublicClientWithOnlySupportedGrantsAndMetadata() {
        var payload = Map.<String, Object>of(
                "redirect_uris", List.of("http://127.0.0.1:45100/callback", CLOUD),
                "token_endpoint_auth_method", "none",
                "scope", "offline_access selfin-mcp:write",
                "jwks_uri", "https://client.example/keys",
                "grant_types", List.of("password"));
        var registration = OAuthRegistration.registration(payload, Set.of(CLOUD));
        assertEquals(payload.get("redirect_uris"), registration.get("redirect_uris"));
        assertEquals(List.of("authorization_code", "refresh_token"), registration.get("grant_types"));
        assertEquals("selfin-mcp:read offline_access selfin-mcp:write", registration.get("scope"));
        assertFalse(registration.containsKey("jwks_uri"));
    }

    @Test
    void onlyRecognizesExactAllowedCallbacksAndMcpScopes() {
        for (String callback : List.of(CLOUD + "/another", "http://example.net/callback",
                "http://127.0.0.1.evil.example/callback", "http://localhost/*",
                "http://user@localhost/callback", "http://localhost/callback#fragment")) {
            assertThrows(IllegalArgumentException.class, () -> OAuthRegistration.registration(
                    Map.of("redirect_uris", List.of(callback), "token_endpoint_auth_method", "none"), Set.of(CLOUD)));
        }
        assertThrows(IllegalArgumentException.class, () -> OAuthRegistration.registration(
                Map.of("redirect_uris", List.of(CLOUD), "token_endpoint_auth_method", "none", "scope", "profile"),
                Set.of(CLOUD)));
    }
}
