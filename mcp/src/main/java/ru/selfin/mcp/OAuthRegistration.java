package ru.selfin.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class OAuthRegistration extends HttpServlet {
    static final String PATH = "/clients-registrations/openid-connect";
    static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final int MAX_BODY = 8192;
    private static final Set<String> SCOPES = Set.of(KeycloakAccess.READ, KeycloakAccess.WRITE, "offline_access");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final URI registration;
    private final Set<String> callbacks;

    OAuthRegistration(URI internalIssuer, Set<String> callbacks) {
        this.registration = URI.create(internalIssuer + PATH);
        this.callbacks = callbacks;
    }

    static Set<String> callbacks(Map<String, String> env) {
        return Arrays.stream(env.getOrDefault("SELFIN_MCP_HTTPS_CALLBACKS", "").split(","))
                .map(String::strip).filter(value -> !value.isEmpty())
                .peek(value -> {
                    if (!"https".equals(callback(value).getScheme())) {
                        throw new IllegalArgumentException("Use exact HTTPS callbacks for SELFIN_MCP_HTTPS_CALLBACKS");
                    }
                }).collect(Collectors.toUnmodifiableSet());
    }

    static URI callback(String value) {
        var uri = URI.create(value);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || value.contains("*") || !uri.equals(uri.normalize())
                || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && LOOPBACK.contains(uri.getHost())))) {
            throw new IllegalArgumentException("Use an exact HTTPS or loopback OAuth callback");
        }
        return uri;
    }

    static Map<String, Object> registration(Map<String, Object> payload, Set<String> httpsCallbacks) {
        if (payload == null || !(payload.get("redirect_uris") instanceof List<?> redirects)
                || redirects.isEmpty() || redirects.size() > 4
                || !"none".equals(payload.get("token_endpoint_auth_method"))
                || !List.of("code").equals(payload.getOrDefault("response_types", List.of("code")))) {
            throw new IllegalArgumentException("A public authorization-code client with a redirect URI is required");
        }
        for (Object entry : redirects) {
            if (!(entry instanceof String value)) {
                throw new IllegalArgumentException("Invalid callback");
            }
            var uri = callback(value);
            if (!("http".equals(uri.getScheme()) || httpsCallbacks.contains(value))) {
                throw new IllegalArgumentException("Callback is not allowed");
            }
        }
        if (!(payload.getOrDefault("scope", "") instanceof String requested)) {
            throw new IllegalArgumentException("Invalid scope");
        }
        var scopes = new LinkedHashSet<>(List.of(KeycloakAccess.READ));
        for (var scope : requested.strip().split(" +")) {
            if (!scope.isEmpty() && !SCOPES.contains(scope)) {
                throw new IllegalArgumentException("Scope is not allowed");
            }
            if (!scope.isEmpty()) scopes.add(scope);
        }
        // Send only supported metadata. Keycloak keeps exact redirects and requires consent and PKCE.
        return Map.of("client_name", "Selfin MCP", "redirect_uris", redirects,
                "grant_types", List.of("authorization_code", "refresh_token"),
                "response_types", List.of("code"), "token_endpoint_auth_method", "none",
                "scope", String.join(" ", scopes));
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var json = McpJsonDefaults.getMapper();
        Map<String, Object> registrationBody;
        try {
            var body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                response.sendError(413);
                return;
            }
            registrationBody = registration(json.readValue(body, new TypeRef<>() {}), callbacks);
        } catch (IOException | IllegalArgumentException badMetadata) {
            respond(response, 400, Map.of("error", "invalid_client_metadata"));
            return;
        }
        try {
            var result = HTTP.send(HttpRequest.newBuilder(registration)
                    .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(registrationBody)))
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() != 201) {
                int status = result.statusCode() >= 500 ? 502 : result.statusCode();
                respond(response, status, Map.of("error", "registration_rejected"));
                return;
            }
            Map<String, Object> registered = json.readValue(result.body(), new TypeRef<>() {});
            registered.remove("registration_access_token");
            registered.remove("registration_client_uri");
            respond(response, 201, registered);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            response.sendError(503);
        } catch (IOException unavailable) {
            if (!response.isCommitted()) response.sendError(502);
        }
    }

    private static void respond(HttpServletResponse response, int status, Map<String, Object> body) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.getWriter().write(McpJsonDefaults.getMapper().writeValueAsString(body));
    }
}
