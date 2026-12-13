package ru.selfin.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static ru.selfin.mcp.McpText.*;

public final class SelfinMcp {

    private static final Map<String, Object> CONFIRMATION_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("confirm", Map.of("type", "boolean", "title", CONFIRM_TITLE)),
            "required", List.of("confirm"));
    private static final String PAGE_FIELDS = """
            "offset":{"type":"integer","minimum":0,"default":0},
            "limit":{"type":"integer","minimum":1,"maximum":100,"default":20}
            """;
    private static final String DRAFT_ID_SCHEMA = """
            {"type":"object","required":["draftId"],"additionalProperties":false,"properties":{
                "draftId":{"type":"string","format":"uuid"}
            }}
            """;
    private static final String PREPARE_ENTRIES_SCHEMA = """
            {"type":"object","required":["source"],"additionalProperties":false,"properties":{
                "source":{"type":"string","enum":["text","statement","image","sms"]},
                "sourceItemCount":{"type":"integer","minimum":1,"maximum":200},
                "replacesDraftId":{"type":"string","format":"uuid"},
                "rows":{"type":"array","maxItems":200,"items":{
                    "type":"object","additionalProperties":false,"properties":{
                        "kind":{"type":"string","enum":["expense","income","fund","plan_expense","plan_income"]},
                        "amount":{"type":"string","pattern":"^[0-9]{1,17}([.][0-9]{1,2})?$"},
                        "date":{"type":"string","pattern":"^(today|yesterday|[0-9]{4}-[0-9]{2}-[0-9]{2})$"},
                        "categoryId":{"type":"string","format":"uuid"},
                        "categoryHint":{"type":"string","maxLength":120},
                        "name":{"type":"string","maxLength":120},
                        "character":{"type":"string","enum":["HIGH","MEDIUM","LOW"]},
                        "fundId":{"type":"string","format":"uuid"},
                        "onCredit":{"type":"boolean"},
                        "planId":{"type":"string","format":"uuid"},
                        "planDate":{"type":"string","pattern":"^(today|yesterday|[0-9]{4}-[0-9]{2}-[0-9]{2})$"},
                        "decision":{"type":"string","enum":["include","skip","separate"]}
                    }
                }},
                "balances":{"type":"array","maxItems":200,"items":{
                    "type":"object","additionalProperties":false,"properties":{
                        "accountId":{"type":"string","format":"uuid"},
                        "amount":{"type":"string","pattern":"^[0-9]{1,17}([.][0-9]{1,2})?$"},
                        "date":{"type":"string","pattern":"^(today|yesterday|[0-9]{4}-[0-9]{2}-[0-9]{2})$"},
                        "decision":{"type":"string","enum":["include","skip"]}
                    }
                }}
            }}
            """;

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "http".equals(args[0])) {
            RemoteMcp.run();
            return;
        }
        if (args.length == 1 && "provision-keycloak".equals(args[0])) {
            ProvisionKeycloak.run();
            return;
        }
        String baseUrl = System.getenv("SELFIN_MCP_BASE_URL");
        String token = System.getenv("SELFIN_MCP_ACCESS_TOKEN");
        if (baseUrl == null || token == null) {
            System.err.println(ENV_REQUIRED);
            System.exit(2);
            return;
        }

        SelfinClient selfin;
        try {
            selfin = new SelfinClient(URI.create(baseUrl), token);
        } catch (IllegalArgumentException exception) {
            System.err.println(ENV_INVALID);
            System.exit(2);
            return;
        }

        var transport = new StdioServerTransportProvider(McpJsonDefaults.getMapper());
        var server = configure(McpServer.sync(transport), selfin);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "selfin-mcp-shutdown"));
    }

    static McpSyncServer configure(McpServer.SyncSpecification<?> specification, SelfinClient selfin) {
        var tools = new Tools(selfin, new PlanTools.State(), new EntryTools.State());
        return configure(specification, exchange -> tools, UnaryOperator.identity());
    }

    static McpSyncServer configure(McpServer.SyncSpecification<?> specification,
                                   Function<McpSyncServerExchange, Tools> tools,
                                   UnaryOperator<SyncToolSpecification> decorate) {
        var tool = McpSchema.Tool.builder("get_available_money",
                        Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .description(GET_AVAILABLE_MONEY)
                .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(true).build())
                .build();
        var registeredTools = List.of(
                new SyncToolSpecification(tool, (exchange, request) ->
                        getAvailableMoney(tools.apply(exchange).selfin, request.arguments())),
                new SyncToolSpecification(planTool("search_expenses", true, SEARCH_EXPENSES, """
                        {"type":"object","additionalProperties":false,"properties":{
                            "from":{"type":"string","format":"date"},
                            "to":{"type":"string","format":"date"},
                            "text":{"type":"string","maxLength":255},
                            "categoryId":{"type":"string","format":"uuid"},
                            "includeEntries":{"type":"boolean","default":false}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).analytics.search(arguments(request, ExpenseAnalytics.Query.class)))),
                new SyncToolSpecification(planTool("get_plan_fact", true, GET_PLAN_FACT, """
                        {"type":"object","required":["month"],"additionalProperties":false,"properties":{
                            "month":{"type":"string","pattern":"^[0-9]{4}-[0-9]{2}$"},
                            "type":{"type":"string","enum":["EXPENSE","INCOME"]}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).analytics.planFact(arguments(request, ExpenseAnalytics.PlanFactQuery.class)))),
                new SyncToolSpecification(planTool("preview_expense", true, PREVIEW_EXPENSE, """
                        {"type":"object","required":["amount","date"],"additionalProperties":false,"properties":{
                            "amount":{"type":"string","pattern":"^[0-9]+([.][0-9]{1,2})?$"},
                            "date":{"type":"string","pattern":"^(tomorrow|today|[0-9]{4}-[0-9]{2}-[0-9]{2})$"},
                            "horizonEndDate":{"type":"string","format":"date"},
                            "keepHorizon":{"type":"boolean","default":false}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).expensePreview.preview(arguments(request, ExpensePreview.Request.class)))),
                new SyncToolSpecification(planTool("get_plan_context", true, GET_PLAN_CONTEXT, """
                        {"type":"object","required":["name","month"],"additionalProperties":false,"properties":{
                            "name":{"type":"string","minLength":1,"maxLength":255},
                            "month":{"type":"string","pattern":"^[0-9]{4}-[0-9]{2}$"},
                            "type":{"type":"string","enum":["EXPENSE","INCOME"]},
                            "includeHistory":{"type":"boolean","default":false}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).plans.context(arguments(request, PlanTools.ContextQuery.class)))),
                new SyncToolSpecification(planTool("get_month_plan_context", true, GET_MONTH_PLAN_CONTEXT, """
                        {"type":"object","required":["month"],"additionalProperties":false,"properties":{
                            "month":{"type":"string","pattern":"^[0-9]{4}-[0-9]{2}$"},
                            "view":{"type":"string","enum":["both","plan","history"],"default":"both"},
                            "historyFrom":{"type":"string","format":"date"},
                            "historyTo":{"type":"string","format":"date"},
                            "categoryId":{"type":"string","format":"uuid"}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).plans.monthContext(arguments(request, MonthPlanContext.Query.class)))),
                new SyncToolSpecification(planTool("prepare_plan", true, PREPARE_PLAN, PREPARE_PLAN_SCHEMA), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).plans.prepare(arguments(request, PrepareRequest.class).rows()))),
                new SyncToolSpecification(planTool("save_plan", false, SAVE_PLAN, """
                        {"type":"object","required":["draftId"],"additionalProperties":false,"properties":{
                            "draftId":{"type":"string","format":"uuid"}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).plans.save(arguments(request, SaveRequest.class).draftId(),
                                lines -> confirm(exchange, CONFIRM_PLAN, lines)))),
                new SyncToolSpecification(planTool("prepare_fact", true, PREPARE_FACT, """
                        {"type":"object","required":["amount"],"additionalProperties":false,"properties":{
                            "name":{"type":"string","minLength":1,"maxLength":255},
                            "amount":{"type":"string","pattern":"^[0-9]+([.][0-9]{1,2})?$"},
                            "date":{"type":"string","pattern":"^(today|yesterday|[0-9]{4}-[0-9]{2}-[0-9]{2})$"},
                            "categoryId":{"type":"string","format":"uuid"},
                            "character":{"type":"string","enum":["HIGH","MEDIUM","LOW"]},
                            "planId":{"type":"string","format":"uuid"},
                            "planDate":{"type":"string","format":"date"},
                            "separatePurchase":{"type":"boolean","default":false}
                        }}
                        """), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).facts.prepare(arguments(request, FactTools.Request.class)))),
                new SyncToolSpecification(planTool("save_fact", false, SAVE_FACT, DRAFT_ID_SCHEMA), (exchange, request) -> planCall(() ->
                        tools.apply(exchange).entries.save(draftId(request), true, lines -> confirm(exchange, CONFIRM_FACT, lines)))),
                new SyncToolSpecification(planTool("get_entry_context", true, GET_ENTRY_CONTEXT, """
                        {"type":"object","additionalProperties":false,"properties":{
                            "section":{"type":"string","enum":["categories","funds","cards"]},%s}}
                        """.formatted(PAGE_FIELDS)), (exchange, request) -> planCall(() -> {
                    onlyKeys(request, "section", "offset", "limit");
                    return tools.apply(exchange).entries.context(arguments(request, EntryQuery.class).section(), page(request));
                })),
                new SyncToolSpecification(entryTool("prepare_entries", false, false, PREPARE_ENTRIES, PREPARE_ENTRIES_SCHEMA),
                        (exchange, request) -> planCall(() -> {
                            onlyKeys(request, "source", "sourceItemCount", "rows", "balances", "replacesDraftId");
                            if (request.arguments() != null && request.arguments().containsKey("sourceItemCount")
                                    && !(request.arguments().get("sourceItemCount") instanceof Integer)) {
                                throw new IllegalArgumentException(INVALID_ARGUMENTS);
                            }
                            return tools.apply(exchange).entries.prepare(arguments(request, EntryTools.Preparation.class));
                        })),
                new SyncToolSpecification(planTool("get_entry_draft", true, GET_ENTRY_DRAFT, """
                        {"type":"object","required":["draftId"],"additionalProperties":false,"properties":{
                            "draftId":{"type":"string","format":"uuid"},%s}}
                        """.formatted(PAGE_FIELDS)), (exchange, request) -> planCall(() -> {
                    onlyKeys(request, "draftId", "offset", "limit");
                    return tools.apply(exchange).entries.get(arguments(request, SaveRequest.class).draftId(), page(request));
                })),
                new SyncToolSpecification(entryTool("commit_entries", false, true, COMMIT_ENTRIES, DRAFT_ID_SCHEMA),
                        (exchange, request) -> planCall(() ->
                                tools.apply(exchange).entries.save(draftId(request), false, lines -> confirm(exchange, CONFIRM_ENTRIES, lines)))),
                new SyncToolSpecification(entryTool("undo_entry", true, true, UNDO_ENTRY, """
                        {"type":"object","additionalProperties":false,"properties":{
                            "draftId":{"type":"string","format":"uuid"},
                            "ref":{"type":"string","format":"uuid"}
                        },"oneOf":[{"required":["draftId"]},{"required":["ref"]}]}
                        """), (exchange, request) -> planCall(() -> {
                    onlyKeys(request, "draftId", "ref");
                    var choice = arguments(request, UndoRequest.class);
                    return tools.apply(exchange).entries.undo(choice.draftId(), choice.ref(), lines -> confirm(exchange, CONFIRM_ENTRY_UNDO, lines));
                })));
        return specification
                .requestTimeout(Duration.ofMinutes(2))
                .serverInfo("selfin", "0.1.0")
                .instructions(INSTRUCTIONS)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .tools(registeredTools.stream().map(decorate).toList())
                .build();
    }

    static final class Tools {
        private final SelfinClient selfin;
        private final PlanTools plans;
        private final EntryTools entries;
        private final FactTools facts;
        private final ExpensePreview expensePreview;
        private final ExpenseAnalytics analytics;

        Tools(SelfinClient selfin, PlanTools.State planState, EntryTools.State entryState) {
            this.selfin = selfin;
            plans = new PlanTools(selfin, planState);
            entries = new EntryTools(selfin, entryState);
            facts = new FactTools(selfin, entries);
            expensePreview = new ExpensePreview(selfin);
            analytics = new ExpenseAnalytics(selfin);
        }
    }

    static McpSchema.CallToolResult getAvailableMoney(SelfinClient selfin, Map<String, Object> arguments) {
        if (arguments != null && !arguments.isEmpty()) {
            return error(FORECAST_NO_ARGS);
        }

        try {
            var forecast = selfin.readAvailableMoney();
            return McpSchema.CallToolResult.builder()
                    .structuredContent(forecast)
                    .addTextContent(McpJsonDefaults.getMapper().writeValueAsString(forecast))
                    .isError(false)
                    .build();
        } catch (SelfinClient.LoginException exception) {
            return error(LOGIN_REQUIRED);
        } catch (SelfinClient.ApiException exception) {
            if (exception.consentRequired()) return error(CONSENT_REQUIRED);
            if (exception.accessDenied()) {
                return error(ACCESS_DENIED);
            }
            return error(FORECAST_UNAVAILABLE);
        } catch (IOException exception) {
            return error(FORECAST_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return error(FORECAST_INTERRUPTED);
        }
    }

    private static McpSchema.Tool planTool(String name, boolean readOnly, String description, String schema) {
        return McpSchema.Tool.builder(name)
                .inputSchema(McpJsonDefaults.getMapper(), schema)
                .description(description)
                .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(readOnly)
                        .destructiveHint(false).idempotentHint(true).build())
                .build();
    }

    private static McpSchema.Tool entryTool(String name, boolean destructive, boolean idempotent,
                                           String description, String schema) {
        return McpSchema.Tool.builder(name).inputSchema(McpJsonDefaults.getMapper(), schema)
                .description(description)
                .annotations(McpSchema.ToolAnnotations.builder().readOnlyHint(false)
                        .destructiveHint(destructive).idempotentHint(idempotent).build())
                .build();
    }

    private static void onlyKeys(McpSchema.CallToolRequest request, String... allowed) {
        if (request.arguments() != null && !List.of(allowed).containsAll(request.arguments().keySet())) {
            throw new IllegalArgumentException(INVALID_ARGUMENTS);
        }
    }

    private static UUID draftId(McpSchema.CallToolRequest request) {
        onlyKeys(request, "draftId");
        return arguments(request, SaveRequest.class).draftId();
    }

    private static EntryTools.Page page(McpSchema.CallToolRequest request) {
        var args = request.arguments() == null ? Map.of() : request.arguments();
        if (args.getOrDefault("offset", 0) instanceof Integer offset
                && args.getOrDefault("limit", 20) instanceof Integer limit) {
            return new EntryTools.Page(offset, limit);
        }
        throw new IllegalArgumentException(INVALID_ARGUMENTS);
    }

    enum Decision { ACCEPT, DECLINE, CANCEL }

    private static Decision confirm(McpSyncServerExchange exchange, String title, List<String> lines) {
        var capabilities = exchange.getClientCapabilities();
        var elicitation = capabilities == null ? null : capabilities.elicitation();
        if (elicitation == null || (elicitation.form() == null && elicitation.url() != null)) {
            throw new IllegalArgumentException(CONFIRM_UNSUPPORTED);
        }
        String message = title + "\n\n" + String.join("\n", lines);
        McpSchema.ElicitResult response;
        try {
            response = exchange.createElicitation(
                    McpSchema.ElicitFormRequest.builder(message, CONFIRMATION_SCHEMA).build());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(CONFIRM_FAILED);
        }
        if (response == null || response.action() == null) {
            throw new IllegalArgumentException(CONFIRM_FAILED);
        }
        return switch (response.action()) {
            case DECLINE -> Decision.DECLINE;
            case CANCEL -> Decision.CANCEL;
            case ACCEPT -> {
                if (response.content() == null || !Boolean.TRUE.equals(response.content().get("confirm"))) {
                    throw new IllegalArgumentException(CONFIRM_FAILED);
                }
                yield Decision.ACCEPT;
            }
        };
    }

    private static <T> T arguments(McpSchema.CallToolRequest request, Class<T> type) {
        try {
            T converted = McpJsonDefaults.getMapper().convertValue(
                    request.arguments() == null ? Map.of() : request.arguments(), type);
            if (converted == null) {
                throw new IllegalArgumentException();
            }
            return converted;
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(INVALID_ARGUMENTS);
        }
    }

    private static McpSchema.CallToolResult planCall(PlanOperation operation) {
        try {
            var result = operation.run();
            return McpSchema.CallToolResult.builder()
                    .structuredContent(result)
                    .addTextContent(McpJsonDefaults.getMapper().writeValueAsString(result))
                    .isError(false)
                    .build();
        } catch (IllegalArgumentException exception) {
            return error(exception.getMessage());
        } catch (SelfinClient.LoginException exception) {
            return error(LOGIN_REQUIRED);
        } catch (SelfinClient.ApiException exception) {
            if (exception.consentRequired()) return error(CONSENT_REQUIRED);
            return error(exception.accessDenied()
                    ? ACCESS_DENIED
                    : exception.quotaExceeded() ? HTTP_WRITE_QUOTA : API_REJECTED);
        } catch (IOException exception) {
            return error(API_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return error(API_INTERRUPTED);
        }
    }

    static McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    private record PrepareRequest(List<PlanTools.RowInput> rows) {}

    private record SaveRequest(UUID draftId) {}

    private record EntryQuery(String section) {}

    private record UndoRequest(UUID draftId, UUID ref) {}

    @FunctionalInterface
    private interface PlanOperation {
        Map<String, Object> run() throws IOException, InterruptedException;
    }
}
