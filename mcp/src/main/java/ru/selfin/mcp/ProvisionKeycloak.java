package ru.selfin.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ru.selfin.mcp.RemoteMcp.required;

/** Configures MCP authorization in an existing Selfin realm. */
final class ProvisionKeycloak {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static final String REALM = "/admin/realms/selfin";
    private static final String FIRST_BROKER = "Selfin first broker login";
    private static final String MCP_REGISTRATION_GUARD = "Require Selfin registration before MCP";
    private static final String SITE_REGISTRATION = "selfin-site-registration";
    private static final String DCR_PROFILE = "selfin-mcp-registration";
    private final String endpoint;
    private final String adminToken;

    private ProvisionKeycloak(String endpoint, String adminToken) {
        this.endpoint = endpoint;
        this.adminToken = adminToken;
    }

    static void run() throws IOException, InterruptedException {
        var env = System.getenv();
        String issuer = RemoteMcp.endpoint(required(env, "SELFIN_MCP_ISSUER_INTERNAL"), "keycloak", true).toString();
        if (!issuer.endsWith("/realms/selfin")) {
            throw new IllegalArgumentException("Use the internal Selfin realm URL");
        }
        String internal = issuer.substring(0, issuer.length() - "/realms/selfin".length());
        String exchangeSecret = required(env, "SELFIN_MCP_CLIENT_SECRET");
        String resource = RemoteMcp.endpoint(required(env, "SELFIN_PUBLIC_URL"), null, false) + "/mcp";
        OAuthRegistration.callbacks(env);
        var admin = new ProvisionKeycloak(internal, login(internal, required(env, "KC_ADMIN_PASSWORD")));
        String read = admin.scope(KeycloakAccess.READ);
        String write = admin.scope(KeycloakAccess.WRITE);
        admin.guardFirstBrokerLogin();

        String exchangeId = admin.client("selfin-mcp", Map.of(
                "name", "Selfin MCP → API",
                "publicClient", false,
                "secret", exchangeSecret,
                "clientAuthenticatorType", "client-secret",
                "standardFlowEnabled", false,
                "attributes", Map.of("standard.token.exchange.enabled", "true", "access.token.lifespan", "60"),
                "defaultClientScopes", List.of("basic"),
                "optionalClientScopes", List.of()));
        admin.mapper(exchangeId, "selfin-api", "included.client.audience", "selfin");

        admin.audienceMapper("/client-scopes/" + read, "mcp-url", "included.custom.audience", resource);
        admin.audienceMapper("/client-scopes/" + read, "mcp-exchange-client", "included.client.audience", "selfin-mcp");
        admin.configureRegistration();
        String redirect = env.getOrDefault("SELFIN_MCP_OAUTH_REDIRECT_URI", "");
        if (!redirect.isBlank()) {
            admin.configureManualClient(required(env, "SELFIN_MCP_OAUTH_CLIENT_ID"),
                    OAuthRegistration.callback(redirect), read, write);
        }
        System.out.println("Selfin MCP OAuth configured");
    }

    private void configureManualClient(String client, URI redirect, String read, String write)
            throws IOException, InterruptedException {
        if (!client.matches("selfin-mcp-[a-zA-Z0-9-]+") || "selfin-mcp".equals(client)) {
            throw new IllegalArgumentException("Use a dedicated selfin-mcp-* OAuth client");
        }
        String clientId = client(client, Map.of(
                "name", "Selfin MCP",
                "publicClient", true,
                "standardFlowEnabled", true,
                "consentRequired", true,
                "redirectUris", List.of(redirect.toString()),
                "attributes", Map.of("pkce.code.challenge.method", "S256"),
                "defaultClientScopes", List.of("basic"),
                "optionalClientScopes", List.of()));
        request("PUT", "/clients/" + clientId + "/default-client-scopes/" + read, null, 204);
        request("PUT", "/clients/" + clientId + "/optional-client-scopes/" + write, null, 204);
    }

    private void configureRegistration() throws IOException, InterruptedException {
        var components = list("/components?parent=" + encode((String) readObject("").get("id"))
                + "&type=org.keycloak.services.clientregistration.policy.ClientRegistrationPolicy");
        for (String provider : List.of("consent-required", "max-clients")) {
            if (components.stream().noneMatch(c -> "anonymous".equals(c.get("subType"))
                    && provider.equals(c.get("providerId")))) {
                throw new IOException("Missing Keycloak anonymous registration policy: " + provider);
            }
        }
        // Only the MCP container can register clients. It validates the exact callbacks before forwarding.
        registrationPolicy(components, "trusted-hosts", Map.of("trusted-hosts", List.of("mcp"),
                "host-sending-registration-request-must-match", List.of("true"),
                "client-uris-must-match", List.of("false")));
        registrationPolicy(components, "allowed-client-templates", Map.of(
                "allowed-client-scopes", List.of(KeycloakAccess.READ, KeycloakAccess.WRITE, "offline_access")));

        policyEntry("/client-policies/profiles", "profiles", Map.of("name", DCR_PROFILE, "executors", List.of(
                Map.of("executor", "pkce-enforcer", "configuration", Map.of("auto-configure", true)))));
        policyEntry("/client-policies/policies", "policies", Map.of(
                "name", DCR_PROFILE, "enabled", true, "profiles", List.of(DCR_PROFILE), "conditions", List.of(
                        Map.of("condition", "client-access-type", "configuration", Map.of("type", List.of("public"))))));
    }

    @SuppressWarnings("unchecked")
    private void registrationPolicy(List<Map<String, Object>> components, String provider, Map<String, Object> settings)
            throws IOException, InterruptedException {
        var existing = components.stream().filter(c -> "anonymous".equals(c.get("subType"))
                && provider.equals(c.get("providerId"))).findFirst().orElseThrow();
        var config = new LinkedHashMap<>((Map<String, Object>) existing.get("config"));
        config.putAll(settings);
        var desired = new LinkedHashMap<>(existing);
        desired.put("config", config);
        request("PUT", "/components/" + existing.get("id"), desired, 204);
    }

    @SuppressWarnings("unchecked")
    private void policyEntry(String path, String kind, Map<String, Object> entry)
            throws IOException, InterruptedException {
        var entries = new ArrayList<>((List<Map<String, Object>>) readObject(path).getOrDefault(kind, List.of()));
        entries.removeIf(e -> DCR_PROFILE.equals(e.get("name")));
        entries.add(entry);
        request("PUT", path, Map.of(kind, entries), 204);
    }

    private void guardFirstBrokerLogin() throws IOException, InterruptedException {
        var siteScope = scope(SITE_REGISTRATION, Map.of(
                "include.in.token.scope", "false", "display.on.consent.screen", "false"));
        request("PUT", "/clients/" + clientId("selfin") + "/default-client-scopes/" + siteScope, null, 204);
        String flows = "/authentication/flows";
        String firstBroker = flows + "/" + encodePath(FIRST_BROKER);
        String guard = flows + "/" + encodePath(MCP_REGISTRATION_GUARD);
        String provider = "/identity-provider/instances/telegram";
        Map<String, Object> telegram = readObject(provider);
        String original = (String) telegram.getOrDefault("firstBrokerLoginFlowAlias", "first broker login");
        if (!list(flows).stream().anyMatch(flow -> FIRST_BROKER.equals(flow.get("alias")))) {
            request("POST", flows + "/" + encodePath(original) + "/copy", Map.of("newName", FIRST_BROKER), 201);
        }
        var executions = list(firstBroker + "/executions");
        var guardExecution = executions.stream().filter(e -> MCP_REGISTRATION_GUARD.equals(e.get("displayName"))).findFirst();
        if (guardExecution.isEmpty()) {
            request("POST", firstBroker + "/executions/flow", Map.of("alias", MCP_REGISTRATION_GUARD,
                    "type", "basic-flow", "provider", "basic-flow"), 201);
            guardExecution = list(firstBroker + "/executions").stream()
                    .filter(e -> MCP_REGISTRATION_GUARD.equals(e.get("displayName"))).findFirst();
        }
        // Only the site performs first-time registration, even if an MCP client omits its read scope.
        ensureExecution(guard, "conditional-client-scope", Map.of("client_scope", SITE_REGISTRATION, "negate", "true"));
        ensureExecution(guard, "deny-access-authenticator", Map.of("denyErrorMessage", McpText.CONSENT_REQUIRED));
        var entry = guardExecution.orElseThrow();
        setRequirement(firstBroker, entry, "CONDITIONAL");
        for (int i = ((Number) entry.get("index")).intValue(); i > 0; i--) {
            request("POST", "/authentication/executions/" + entry.get("id") + "/raise-priority", null, 204);
        }
        if (!FIRST_BROKER.equals(original)) {
            telegram.put("firstBrokerLoginFlowAlias", FIRST_BROKER);
            request("PUT", provider, telegram, 204);
        }
    }

    private void ensureExecution(String flow, String provider, Map<String, String> config)
            throws IOException, InterruptedException {
        String path = flow + "/executions";
        var existing = list(path).stream().filter(e -> provider.equals(e.get("providerId"))).findFirst();
        if (existing.isEmpty()) {
            request("POST", path + "/execution", Map.of("provider", provider), 201);
            existing = list(path).stream().filter(e -> provider.equals(e.get("providerId"))).findFirst();
        }
        var execution = existing.orElseThrow();
        var configId = execution.get("authenticationConfig");
        if (configId == null) {
            request("POST", "/authentication/executions/" + execution.get("id") + "/config",
                    Map.of("alias", "Selfin MCP " + provider, "config", config), 201);
        } else {
            request("PUT", "/authentication/config/" + configId,
                    Map.of("id", configId, "alias", "Selfin MCP " + provider, "config", config), 204);
        }
        setRequirement(flow, execution, "REQUIRED");
    }

    private void setRequirement(String flow, Map<String, Object> execution, String requirement)
            throws IOException, InterruptedException {
        if (!requirement.equals(execution.get("requirement"))) {
            request("PUT", flow + "/executions", Map.of("id", execution.get("id"), "requirement", requirement), 204);
        }
    }

    private Map<String, Object> readObject(String path) throws IOException, InterruptedException {
        return McpJsonDefaults.getMapper().readValue(request("GET", path, null, 200), new TypeRef<>() {});
    }

    private static String encodePath(String value) {
        return encode(value).replace("+", "%20");
    }

    private String client(String name, Map<String, Object> settings) throws IOException, InterruptedException {
        var desired = new LinkedHashMap<>(settings);
        desired.putAll(Map.of("clientId", name, "protocol", "openid-connect", "enabled", true,
                "fullScopeAllowed", false, "implicitFlowEnabled", false, "directAccessGrantsEnabled", false,
                "serviceAccountsEnabled", false));
        var existing = list("/clients?clientId=" + encode(name)).stream()
                .filter(c -> name.equals(c.get("clientId"))).findFirst();
        if (existing.isPresent()) {
            var id = (String) existing.get().get("id");
            request("PUT", "/clients/" + id, desired, 204);
            return id;
        }
        request("POST", "/clients", desired, 201);
        return clientId(name);
    }

    private String clientId(String name) throws IOException, InterruptedException {
        return list("/clients?clientId=" + encode(name)).stream().filter(c -> name.equals(c.get("clientId")))
                .map(c -> (String) c.get("id")).findFirst().orElseThrow();
    }

    private String scope(String name) throws IOException, InterruptedException {
        return scope(name, Map.of("include.in.token.scope", "true", "display.on.consent.screen", "true",
                "consent.screen.text", name.equals(KeycloakAccess.READ)
                        ? McpText.OAUTH_CONSENT_READ : McpText.OAUTH_CONSENT_WRITE));
    }

    private String scope(String name, Map<String, String> attributes) throws IOException, InterruptedException {
        var existing = list("/client-scopes").stream().filter(s -> name.equals(s.get("name"))).findFirst();
        if (existing.isPresent()) {
            return (String) existing.get().get("id");
        }
        request("POST", "/client-scopes", Map.of("name", name, "protocol", "openid-connect",
                "attributes", attributes), 201);
        return list("/client-scopes").stream().filter(s -> name.equals(s.get("name")))
                .map(s -> (String) s.get("id")).findFirst().orElseThrow();
    }

    private void mapper(String client, String name, String property, String audience)
            throws IOException, InterruptedException {
        audienceMapper("/clients/" + client, name, property, audience);
    }

    private void audienceMapper(String owner, String name, String property, String audience)
            throws IOException, InterruptedException {
        String path = owner + "/protocol-mappers/models";
        var desired = new LinkedHashMap<String, Object>(Map.of("name", name, "protocol", "openid-connect",
                "protocolMapper", "oidc-audience-mapper",
                "config", Map.of(property, audience, "access.token.claim", "true", "id.token.claim", "false")));
        var existing = list(path).stream().filter(m -> name.equals(m.get("name"))).findFirst();
        if (existing.isPresent()) {
            var id = (String) existing.get().get("id");
            desired.put("id", id);
            request("PUT", path + "/" + id, desired, 204);
        } else {
            request("POST", path, desired, 201);
        }
    }

    private List<Map<String, Object>> list(String path) throws IOException, InterruptedException {
        return McpJsonDefaults.getMapper().readValue(request("GET", path, null, 200), new TypeRef<>() {});
    }

    private String request(String method, String path, Map<String, Object> body, int status)
            throws IOException, InterruptedException {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(endpoint + REALM + path))
                .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + adminToken)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(McpJsonDefaults.getMapper().writeValueAsBytes(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != status) {
            throw new IOException("Keycloak MCP setup failed: " + method + " " + path + " HTTP " + response.statusCode());
        }
        return response.body();
    }

    private static String login(String endpoint, String password) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(endpoint + "/realms/master/protocol/openid-connect/token"))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=password&client_id=admin-cli&username=admin&password="
                        + encode(password))).build();
        Instant deadline = Instant.now().plusSeconds(240);
        do {
            try {
                var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    Map<String, String> token = McpJsonDefaults.getMapper().readValue(response.body(), new TypeRef<>() {});
                    return token.get("access_token");
                }
                if (response.statusCode() == 400 || response.statusCode() == 401) {
                    break;
                }
            } catch (IOException e) {
                // Keycloak can be starting during the first Compose run.
            }
            Thread.sleep(Duration.ofSeconds(2));
        } while (Instant.now().isBefore(deadline));
        throw new IOException("Keycloak did not accept MCP setup login");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
