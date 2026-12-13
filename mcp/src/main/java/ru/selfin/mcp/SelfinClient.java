package ru.selfin.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class SelfinClient {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final McpJsonMapper JSON = McpJsonDefaults.getMapper();

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final URI baseUrl;
    private final AccessToken accessToken;

    SelfinClient(URI baseUrl, String accessToken) {
        this(baseUrl, fixedToken(accessToken));
    }

    SelfinClient(URI baseUrl, AccessToken accessToken) {
        this(baseUrl, accessToken, false);
    }

    SelfinClient(URI baseUrl, AccessToken accessToken, boolean compose) {
        String host = baseUrl.getHost();
        String scheme = baseUrl.getScheme();
        String path = baseUrl.getPath();
        if (host == null || baseUrl.getUserInfo() != null || baseUrl.getQuery() != null
                || baseUrl.getFragment() != null || !(path.isEmpty() || path.equals("/"))
                || !("https".equals(scheme) || ("http".equals(scheme)
                && (LOOPBACK.contains(host) || (compose && "backend".equals(host)))))) {
            throw new IllegalArgumentException("Invalid Selfin API origin");
        }
        this.baseUrl = baseUrl;
        this.accessToken = accessToken;
    }

    private static AccessToken fixedToken(String token) {
        if (token.isBlank()) {
            throw new IllegalArgumentException("Empty Selfin access token");
        }
        return () -> token;
    }

    Map<String, Object> readAvailableMoney() throws IOException, InterruptedException {
        var pocket = JSON.readValue(get("/pocket"), Pocket.class);
        if (pocket == null) {
            throw new IOException("Empty forecast");
        }

        return PocketView.of(pocket);
    }

    LocalDate today() throws IOException, InterruptedException {
        var pocket = JSON.readValue(get("/pocket"), PocketCalendar.class);
        if (pocket == null || pocket.trajectory() == null || pocket.trajectory().isEmpty()) {
            throw new IOException("Missing Selfin calendar");
        }
        var firstDay = pocket.trajectory().getFirst();
        if (firstDay == null || firstDay.date() == null) {
            throw new IOException("Missing Selfin calendar date");
        }
        return firstDay.date();
    }

    List<Category> categories() throws IOException, InterruptedException {
        return JSON.readValue(get("/categories"), new TypeRef<List<Category>>() {});
    }

    List<PlanEvent> events(LocalDate start, LocalDate end) throws IOException, InterruptedException {
        return JSON.readValue(get("/events?startDate=" + start + "&endDate=" + end),
                new TypeRef<List<PlanEvent>>() {});
    }

    List<IndefinitePlanRule> indefinitePlanRules() throws IOException, InterruptedException {
        return JSON.readValue(get("/events/indefinite-plan-rules"), new TypeRef<List<IndefinitePlanRule>>() {});
    }

    PlanFactReport planFact(LocalDate monthStart) throws IOException, InterruptedException {
        var response = JSON.readValue(get("/analytics/report?date=" + monthStart), AnalyticsReport.class);
        if (response == null || response.planFact() == null) {
            throw new IOException("Missing Selfin plan-fact report");
        }
        return response.planFact();
    }

    FactSearch facts(LocalDate start, LocalDate end, String query, UUID categoryId)
            throws IOException, InterruptedException {
        String path = "/events/search?from=" + start + "&to=" + end + "&factsOnly=true";
        if (query != null && !query.isBlank()) {
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8)
                    .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
            path += "&q=" + encoded;
        }
        if (categoryId != null) {
            path += "&categoryId=" + categoryId;
        }
        return JSON.readValue(get(path), FactSearch.class);
    }

    PlanEvent createPlan(UUID attemptKey, PlanInput plan) throws IOException, InterruptedException {
        return post("/events", attemptKey, plan, 200, PlanEvent.class);
    }

    Map<String, Object> entryDraft(String path, boolean post, UUID attempt, Object input)
            throws IOException, InterruptedException {
        var builder = request("/entry-drafts" + path);
        if (attempt != null) {
            builder.header("Idempotency-Key", attempt.toString());
        }
        if (post) {
            builder.POST(input == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(input)));
            if (input != null) builder.header("Content-Type", "application/json");
        }
        var response = exchange(builder.build(), 200, 201, 400, 404, 409, 410, 422, 429);
        Map<String, Object> result;
        try {
            result = JSON.readValue(response.body(), new TypeRef<Map<String, Object>>() {});
        } catch (IOException | RuntimeException invalid) {
            if (response.statusCode() < 400) throw new IOException("Invalid entry draft response", invalid);
            result = null;
        }
        if (response.statusCode() < 400 && result != null) return result;
        if (response.statusCode() < 400) throw new IOException("Empty entry draft response");
        if (result != null && result.get("status") instanceof String && result.get("reason") instanceof String) {
            return result;
        }
        return Map.of("status", "rejected");
    }

    SandboxForecast previewExpense(String scope, BigDecimal amount, LocalDate date)
            throws IOException, InterruptedException {
        return post("/pocket/sandbox", null,
                new SandboxInput(scope, List.of(new TrialExpense(amount, date)), List.of()),
                200, SandboxForecast.class);
    }

    private <T> T post(String path, UUID attemptKey, Object input, int status, Class<T> type)
            throws IOException, InterruptedException {
        var builder = request(path).header("Content-Type", "application/json");
        if (attemptKey != null) {
            builder.header("Idempotency-Key", attemptKey.toString());
        }
        var post = builder.POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(input))).build();
        return JSON.readValue(exchange(post, status).body(), type);
    }

    private String get(String path) throws IOException, InterruptedException {
        return send(request(path).GET().build());
    }

    private HttpRequest.Builder request(String path) throws LoginException {
        String token;
        try {
            token = accessToken.get();
        } catch (IOException error) {
            throw new LoginException(error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new LoginException(error);
        }
        return HttpRequest.newBuilder(baseUrl.resolve("/api/v1" + path))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token);
    }

    private String send(HttpRequest request) throws IOException, InterruptedException {
        return exchange(request, 200).body();
    }

    private HttpResponse<String> exchange(HttpRequest request, int... statuses) throws IOException, InterruptedException {
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        for (int status : statuses) {
            if (response.statusCode() == status) {
                return response;
            }
        }
        if (response.statusCode() == 401) {
            throw new LoginException(null);
        }
        throw new ApiException(response.statusCode(), response.statusCode() == 403
                && response.body().contains("\"CONSENT_REQUIRED\""));
    }

    record Category(UUID id, String name, String type, String priority, String systemKind) {}

    record IndefinitePlanRule(UUID id, UUID categoryId, String type, BigDecimal plannedAmount, String priority,
                              String description, String frequency, Integer dayOfMonth, Integer monthOfYear,
                              Integer dayOfWeek, LocalDate startDate, LocalDate lastPlannedDate) {}

    record PlanEvent(UUID id, LocalDate date, UUID categoryId, String categoryName, String type,
                     BigDecimal plannedAmount, BigDecimal factAmount, String status, String priority,
                     String description, String eventKind, UUID recurringRuleId, String wishlistStatus,
                     String recurringFrequency, Integer recurringDayOfMonth, Integer recurringMonthOfYear,
                     Integer recurringDayOfWeek,
                     LocalDate recurringStartDate, LocalDate recurringEndDate,
                     int linkedFactsCount, BigDecimal linkedFactsAmount, boolean onCredit) {
        PlanEvent(UUID id, LocalDate date, UUID categoryId, String categoryName, String type,
                  BigDecimal plannedAmount, BigDecimal factAmount, String status, String priority,
                  String description, String eventKind, UUID recurringRuleId, String wishlistStatus,
                  String recurringFrequency, Integer recurringDayOfMonth, Integer recurringMonthOfYear,
                  LocalDate recurringStartDate, LocalDate recurringEndDate,
                  int linkedFactsCount, BigDecimal linkedFactsAmount, boolean onCredit) {
            this(id, date, categoryId, categoryName, type, plannedAmount, factAmount, status, priority,
                    description, eventKind, recurringRuleId, wishlistStatus, recurringFrequency,
                    recurringDayOfMonth, recurringMonthOfYear, null, recurringStartDate, recurringEndDate,
                    linkedFactsCount, linkedFactsAmount, onCredit);
        }
    }

    private record AnalyticsReport(PlanFactReport planFact) {}

    record PlanFactReport(List<CategoryPlanFact> categories, BigDecimal totalPlannedIncome, BigDecimal totalFactIncome,
                          BigDecimal totalPlannedExpense, BigDecimal totalFactExpense) {}

    record CategoryPlanFact(String categoryName, String type, BigDecimal planned, BigDecimal fact) {}

    record FactSearch(List<PlanEvent> rows, int total) {}

    record PlanInput(LocalDate date, UUID categoryId, String type, BigDecimal plannedAmount,
                     String priority, String description, Recurring recurring) {}

    record Recurring(String frequency, int dayOfMonth, LocalDate startDate, LocalDate endDate) {}

    private record SandboxInput(String scope, List<TrialExpense> tryOn, List<?> exclude) {}

    private record TrialExpense(BigDecimal amount, LocalDate date) {}

    record SandboxForecast(SandboxPocket baseline, SandboxPocket fitted) {}

    record SandboxPocket(BigDecimal pocket, BigDecimal buffer, Horizon horizon, LocalDate checkpointDate,
                         Boolean planHasExpectations, Minimum minPoint, List<SandboxDay> trajectory) {}

    record Minimum(LocalDate date, BigDecimal balance) {}

    record SandboxDay(LocalDate date, BigDecimal balance, BigDecimal income) {}

    private record PocketCalendar(List<TrajectoryDate> trajectory) {}

    record TrajectoryDate(LocalDate date) {}

    record Pocket(BigDecimal pocket, BigDecimal buffer, LocalDate checkpointDate, Horizon horizon,
                  Boolean planHasExpectations, Minimum minPoint, Minimum minPointWithForecast,
                  BigDecimal pocketWithForecast, BigDecimal pocketWithDeposits,
                  List<BreakdownLine> breakdown, List<TrajectoryDate> trajectory,
                  List<Upcoming> upcoming) {
        Pocket {
            Objects.requireNonNull(pocket);
            Objects.requireNonNull(buffer);
            Objects.requireNonNull(horizon);
            Objects.requireNonNull(planHasExpectations);
            Objects.requireNonNull(minPoint);
            Objects.requireNonNull(minPoint.date());
            Objects.requireNonNull(minPoint.balance());
            breakdown = List.copyOf(breakdown);
            trajectory = List.copyOf(trajectory);
            upcoming = List.copyOf(upcoming);
        }
    }

    record Horizon(LocalDate endDate, String label, Boolean fallback) {
        Horizon {
            Objects.requireNonNull(endDate);
            Objects.requireNonNull(label);
            Objects.requireNonNull(fallback);
        }
    }

    record Upcoming(UUID id, LocalDate date, boolean overdue, String description, String categoryName) {}

    record BreakdownLine(String type, BigDecimal amount, List<String> details) {
        BreakdownLine {
            Objects.requireNonNull(type);
            Objects.requireNonNull(amount);
            details = List.copyOf(details);
        }
    }

    @FunctionalInterface
    interface AccessToken {
        String get() throws IOException, InterruptedException;
    }

    static final class LoginException extends IOException {
        LoginException(Throwable cause) {
            super("Selfin login failed", cause);
        }
    }

    static final class ApiException extends IOException {
        private final int status;
        private final boolean consentRequired;

        ApiException(int status) {
            this(status, false);
        }

        private ApiException(int status, boolean consentRequired) {
            super("Selfin API returned HTTP " + status);
            this.status = status;
            this.consentRequired = consentRequired;
        }

        boolean consentRequired() {
            return consentRequired;
        }

        boolean accessDenied() {
            return status == 403;
        }

        boolean quotaExceeded() {
            return status == 429;
        }

        boolean rejectedWrite() {
            return switch (status) {
                case 400, 403, 404, 422, 429 -> true;
                default -> false;
            };
        }
    }
}
