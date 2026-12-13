package ru.selfin.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.HttpHeaders;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

final class RemoteMcp implements Filter {
    private static final String ENDPOINT = "/mcp";
    private static final String METADATA = "/.well-known/oauth-protected-resource/mcp";
    private static final String ROOT_METADATA = "/.well-known/oauth-protected-resource";
    private static final String ACCESS = RemoteMcp.class.getName();
    private static final int MAX_SESSIONS = 256;
    private static final int MAX_SESSIONS_PER_PERSON = 8;
    private static final int STARTS_PER_MINUTE = 12;
    private static final int MAX_BODY = 1024 * 1024;
    private static final int CALLS_PER_MINUTE = 60;
    private static final Set<String> WRITE_TOOLS = Set.of("prepare_plan", "save_plan", "prepare_fact", "save_fact",
            "prepare_entries", "commit_entries", "undo_entry");
    private static final Set<String> AUDIT_OUTCOMES = Set.of("prepared", "clarify", "saved", "stale", "expired",
            "not_found", "conflict", "rejected", "unknown", "declined", "undone");
    private static final System.Logger LOG = System.getLogger(RemoteMcp.class.getName());
    private static final Duration SESSION_LIFETIME = Duration.ofHours(2);
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    private final String origin;
    private final KeycloakAccess auth;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<Session> starting = new HashSet<>();
    private final Map<String, Integer> calls = new HashMap<>();
    private final Map<String, Integer> starts = new HashMap<>();
    private long currentMinute;

    RemoteMcp(String origin, KeycloakAccess auth) {
        this.origin = origin;
        this.auth = auth;
    }

    static void run() throws Exception {
        var env = System.getenv();
        String origin = endpoint(required(env, "SELFIN_PUBLIC_URL"), null, false).toString();
        String issuer = endpoint(required(env, "SELFIN_MCP_ISSUER"), null, true).toString();
        URI internalIssuer = endpoint(required(env, "SELFIN_MCP_ISSUER_INTERNAL"), "keycloak", true);
        URI api = URI.create(required(env, "SELFIN_MCP_BASE_URL"));
        new SelfinClient(api, () -> { throw new IOException("No request"); }, true);

        var auth = new KeycloakAccess(issuer, internalIssuer, origin + ENDPOINT,
                required(env, "SELFIN_MCP_CLIENT_SECRET"));
        var filter = new RemoteMcp(origin, auth);
        var transport = HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(ENDPOINT)
                .contextExtractor(request -> McpTransportContext.create(Map.of(ACCESS, request.getAttribute(ACCESS))))
                .keepAliveInterval(Duration.ofSeconds(15))
                .sessionSweepInterval(Duration.ofMinutes(15))
                .maxRequestSize(MAX_BODY)
                .build();
        var server = SelfinMcp.configure(McpServer.sync(transport), exchange -> {
                    var request = (RequestAccess) exchange.transportContext().get(ACCESS);
                    var selfin = new SelfinClient(api, auth.forApi(request.principal, request.bearer), true);
                    return new SelfinMcp.Tools(selfin, request.session.plans, request.session.entries);
                }, filter::audit);

        var tomcat = new Tomcat();
        String base = Files.createTempDirectory("selfin-mcp").toString();
        tomcat.setBaseDir(base);
        tomcat.setPort(Integer.parseInt(env.getOrDefault("SELFIN_MCP_PORT", "8080")));
        tomcat.getConnector().setProperty("address", env.getOrDefault("SELFIN_MCP_BIND", "127.0.0.1"));
        var context = tomcat.addContext("", base);
        Tomcat.addServlet(context, "mcp", transport).setAsyncSupported(true);
        context.addServletMappingDecoded(ENDPOINT, "mcp");
        Tomcat.addServlet(context, "mcp-metadata", new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                response.setHeader("Cache-Control", "no-store");
                response.setContentType("application/json");
                response.getWriter().write(McpJsonDefaults.getMapper().writeValueAsString(Map.of(
                        "resource", origin + ENDPOINT,
                        "authorization_servers", List.of(issuer),
                        "scopes_supported", List.of(KeycloakAccess.READ, KeycloakAccess.WRITE),
                        "bearer_methods_supported", List.of("header"))));
            }
        });
        context.addServletMappingDecoded(METADATA, "mcp-metadata");
        context.addServletMappingDecoded(ROOT_METADATA, "mcp-metadata");
        String registrationPath = URI.create(issuer).getPath() + OAuthRegistration.PATH;
        Tomcat.addServlet(context, "mcp-registration", new OAuthRegistration(internalIssuer, OAuthRegistration.callbacks(env)));
        context.addServletMappingDecoded(registrationPath, "mcp-registration");
        var definition = new FilterDef();
        definition.setFilterName("mcp-auth");
        definition.setFilter(filter);
        definition.setAsyncSupported("true");
        context.addFilterDef(definition);
        var mapping = new FilterMap();
        mapping.setFilterName("mcp-auth");
        mapping.addURLPattern(ENDPOINT);
        mapping.setDispatcher(DispatcherType.REQUEST.name());
        context.addFilterMap(mapping);
        tomcat.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "selfin-mcp-shutdown"));
        tomcat.getServer().await();
    }

    @Override
    public void doFilter(ServletRequest input, ServletResponse output, FilterChain chain)
            throws IOException, ServletException {
        var request = (HttpServletRequest) input;
        var response = (HttpServletResponse) output;
        response.setHeader("Cache-Control", "no-store");
        var origins = Collections.list(request.getHeaders("Origin"));
        if (!origins.isEmpty() && !origins.equals(List.of(origin))) {
            response.setStatus(403);
            return;
        }
        var headers = Collections.list(request.getHeaders("Authorization"));
        String credential = headers.size() == 1 ? headers.getFirst() : "";
        if (credential.length() <= 7 || !credential.regionMatches(true, 0, "Bearer ", 0, 7)) {
            challenge(response, 401, KeycloakAccess.READ, null);
            return;
        }
        String bearer = credential.substring(7);
        KeycloakAccess.Principal principal;
        try {
            principal = auth.authenticate(bearer);
        } catch (KeycloakAccess.InvalidToken e) {
            challenge(response, 401, KeycloakAccess.READ, "invalid_token");
            return;
        }
        if (!principal.scopes().contains(KeycloakAccess.READ)) {
            challenge(response, 403, KeycloakAccess.READ, "insufficient_scope");
            return;
        }
        boolean initializing = false;
        if ("POST".equals(request.getMethod())) {
            byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                response.setStatus(413);
                return;
            }
            var message = readMessage(body);
            initializing = "initialize".equals(message.get("method"));
            String tool = requestedTool(message);
            if (tool != null && WRITE_TOOLS.contains(tool) && !principal.scopes().contains(KeycloakAccess.WRITE)) {
                challenge(response, 403, KeycloakAccess.READ + " " + KeycloakAccess.WRITE, "insufficient_scope");
                return;
            }
            request = replayBody(request, body);
        }
        var sessionIds = Collections.list(request.getHeaders(HttpHeaders.MCP_SESSION_ID));
        if (sessionIds.size() > 1) {
            response.setStatus(400);
            return;
        }
        if (initializing) {
            if (!sessionIds.isEmpty()) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                return;
            }
            initialize(request, response, chain, principal, bearer);
            return;
        }
        if (sessionIds.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        String id = sessionIds.getFirst();
        Session session = sessions.get(id);
        if (session == null || session.expired()) {
            response.setStatus(404);
            return;
        }
        if (!session.matches(principal)) {
            response.setStatus(404);
            return;
        }
        request.setAttribute(ACCESS, new RequestAccess(principal, bearer, session));
        chain.doFilter(request, response);
        if (response.getStatus() == 404 || ("DELETE".equals(request.getMethod()) && response.getStatus() < 300)) {
            sessions.remove(id, session);
        }
    }

    private void initialize(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
                            KeycloakAccess.Principal principal, String bearer) throws ServletException, IOException {
        if (!allowStart(principal.subject(), Instant.now().getEpochSecond() / 60)) {
            response.setStatus(429);
            return;
        }
        var session = new Session(principal);
        synchronized (sessions) {
            sessions.values().removeIf(Session::expired);
            long owned = Stream.concat(sessions.values().stream(), starting.stream())
                    .filter(active -> active.subject.equals(principal.subject())).count();
            if (owned >= MAX_SESSIONS_PER_PERSON) {
                response.setStatus(429);
                return;
            }
            if (sessions.size() + starting.size() >= MAX_SESSIONS) {
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            starting.add(session);
        }
        request.setAttribute(ACCESS, new RequestAccess(principal, bearer, session));
        try {
            chain.doFilter(request, new HttpServletResponseWrapper(response) {
                private void register(String name, String value) {
                    if (!HttpHeaders.MCP_SESSION_ID.equalsIgnoreCase(name) || value == null || value.isBlank()) return;
                    synchronized (sessions) {
                        if (starting.remove(session)) sessions.put(value, session);
                    }
                }

                @Override
                public void setHeader(String name, String value) {
                    register(name, value);
                    super.setHeader(name, value);
                }

                @Override
                public void addHeader(String name, String value) {
                    register(name, value);
                    super.addHeader(name, value);
                }
            });
        } finally {
            synchronized (sessions) {
                starting.remove(session);
            }
        }
    }

    private void challenge(HttpServletResponse response, int status, String scope, String error) {
        response.setHeader("WWW-Authenticate", "Bearer resource_metadata=\"" + origin + METADATA
                + "\", scope=\"" + scope + "\"" + (error == null ? "" : ", error=\"" + error + "\""));
        response.setStatus(status);
    }

    static String requestedTool(Map<?, ?> message) {
        if ("tools/call".equals(message.get("method"))
                && message.get("params") instanceof Map<?, ?> params && params.get("name") instanceof String name) {
            return name;
        }
        return null;
    }

    static Map<?, ?> readMessage(byte[] body) {
        try {
            var message = McpJsonDefaults.getMapper().readValue(body, Map.class);
            return message == null ? Map.of() : message;
        } catch (IOException | RuntimeException malformed) {
            // Keep malformed requests out of the session initialization path.
            return Map.of();
        }
    }

    private static HttpServletRequest replayBody(HttpServletRequest request, byte[] body) {
        return new HttpServletRequestWrapper(request) {
            private final ByteArrayInputStream bytes = new ByteArrayInputStream(body);
            private final ServletInputStream stream = new ServletInputStream() {
                @Override public int read() { return bytes.read(); }
                @Override public int read(byte[] buffer, int start, int length) { return bytes.read(buffer, start, length); }
                @Override public boolean isFinished() { return bytes.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            };

            @Override public ServletInputStream getInputStream() { return stream; }
        };
    }

    private SyncToolSpecification audit(SyncToolSpecification specification) {
        String tool = specification.tool().name();
        return new SyncToolSpecification(specification.tool(), (exchange, request) -> {
            var access = (RequestAccess) exchange.transportContext().get(ACCESS);
            long started = System.nanoTime();
            String outcome = "error";
            int rows = 0;
            try {
                // Keep a second scope check at the handler boundary, including if the transport parser changes.
                if (WRITE_TOOLS.contains(tool) && !access.principal.scopes().contains(KeycloakAccess.WRITE)) {
                    outcome = "insufficient_scope";
                    return SelfinMcp.error(McpText.HTTP_WRITE_SCOPE);
                }
                if (!allowCall(access.principal.subject(), Instant.now().getEpochSecond() / 60)) {
                    outcome = "rate_limited";
                    return SelfinMcp.error(McpText.HTTP_RATE_LIMIT);
                }
                var result = specification.callHandler().apply(exchange, request);
                outcome = Boolean.TRUE.equals(result.isError()) ? "tool_error" : "ok";
                if (result.structuredContent() instanceof Map<?, ?> content) {
                    if (content.get("status") instanceof String status && AUDIT_OUTCOMES.contains(status)) {
                        outcome = status;
                    }
                    if (content.get("savedCount") instanceof Number count) rows = count.intValue();
                    else if (content.get("rows") instanceof List<?> returned) rows = returned.size();
                }
                return result;
            } finally {
                LOG.log(System.Logger.Level.INFO, "mcp tool={0} outcome={1} duration_ms={2} rows={3}",
                        tool, outcome, Duration.ofNanos(System.nanoTime() - started).toMillis(), rows);
            }
        });
    }

    synchronized boolean allowCall(String subject, long minute) {
        return takeSlot(calls, CALLS_PER_MINUTE, subject, minute);
    }

    synchronized boolean allowStart(String subject, long minute) {
        return takeSlot(starts, STARTS_PER_MINUTE, subject, minute);
    }

    private boolean takeSlot(Map<String, Integer> bucket, int limit, String subject, long minute) {
        if (minute > currentMinute) {
            calls.clear();
            starts.clear();
            currentMinute = minute;
        }
        int count = bucket.getOrDefault(subject, 0);
        if (count >= limit) return false;
        bucket.put(subject, count + 1);
        return true;
    }

    static String required(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + key);
        }
        return value;
    }

    static URI endpoint(String value, String internalHost, boolean hasPath) {
        URI uri = URI.create(value);
        String host = uri.getHost();
        if (host == null || uri.getRawAuthority() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null
                || (!hasPath && !uri.getPath().isEmpty()) || value.endsWith("/")
                || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && (host.equals(internalHost) || LOOPBACK.contains(host))))) {
            throw new IllegalArgumentException("Invalid MCP endpoint configuration");
        }
        return uri;
    }

    private static final class Session {
        private final String subject;
        private final String client;
        private final String login;
        private final Instant expiresAt = Instant.now().plus(SESSION_LIFETIME);
        private final PlanTools.State plans = new PlanTools.State();
        private final EntryTools.State entries = new EntryTools.State();

        private Session(KeycloakAccess.Principal principal) {
            subject = principal.subject();
            client = principal.client();
            login = principal.loginSession();
        }

        private boolean matches(KeycloakAccess.Principal principal) {
            return subject.equals(principal.subject()) && client.equals(principal.client())
                    && login.equals(principal.loginSession());
        }

        private boolean expired() {
            return !expiresAt.isAfter(Instant.now());
        }
    }

    private static final class RequestAccess {
        private final KeycloakAccess.Principal principal;
        private final String bearer;
        private final Session session;

        private RequestAccess(KeycloakAccess.Principal principal, String bearer, Session session) {
            this.principal = principal;
            this.bearer = bearer;
            this.session = session;
        }
    }
}
