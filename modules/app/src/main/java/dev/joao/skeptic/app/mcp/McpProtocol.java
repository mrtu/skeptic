package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.ask.AskToolRegistry;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainToolRegistry;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The stateless MCP protocol that claude CLI 2.1.322 speaks (S3b): one JSON-RPC request per HTTP POST, no
 * {@code initialize} handshake, the protocol version in {@code _meta}. Methods: {@code server/discover},
 * {@code tools/list}, {@code tools/call} and {@code ping}. Notifications get 202.
 *
 * <p>Response shapes and HTTP status codes follow the MCP Java SDK's {@code HttpServletMcpTransport}, which S3b
 * recorded working with the CLI. The caller is already authenticated: the {@link ReviewScope} comes from its token
 * and is the only scope any tool sees. An ask job's token (THR-5) is served its own {@link AskToolRegistry} through
 * {@link #handleAsk}, bound to its {@link AskScope}: the same protocol over another tool set, so a review token never
 * lists or calls an ask tool and an ask token never a submission tool.
 */
@Slf4j
public final class McpProtocol {

    /** The protocol revision of claude CLI 2.1.322 (S3b). */
    public static final String PROTOCOL_VERSION = "2026-07-28";

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    /** The SDK's code for a client that tries the {@code initialize} handshake. */
    static final int HANDSHAKE_UNSUPPORTED = -32022;

    /** An HTTP answer: status and, unless 202, a JSON body. */
    public record Response(int status, Optional<JsonNode> body) {}

    /** The tools one request is served, whichever kind of token it carries. */
    interface Served {
        /** The job whose token the request carries, for the per-token share of the call slots and the log. */
        String job();

        Set<String> listTools();

        Optional<JsonNode> inputSchema(String tool);

        Optional<JsonNode> outputSchema(String tool);

        ToolResult call(String tool, JsonNode args);
    }

    /** A review's tools, every call with the review's scope. */
    private record Review(ToolRegistry tools, ReviewScope scope) implements Served {
        @Override
        public String job() {
            return scope.job().value();
        }

        @Override
        public Set<String> listTools() {
            return tools.listTools();
        }

        @Override
        public Optional<JsonNode> inputSchema(String tool) {
            return tools.getInputSchema(tool);
        }

        @Override
        public Optional<JsonNode> outputSchema(String tool) {
            return tools.getOutputSchema(tool);
        }

        @Override
        public ToolResult call(String tool, JsonNode args) {
            return tools.call(scope, tool, args);
        }
    }

    /** An ask job's tools, bound to its scope, which the registry checks again on every call. */
    private record Ask(AskToolRegistry tools, AskScope scope) implements Served {
        @Override
        public String job() {
            return scope.job().value();
        }

        @Override
        public Set<String> listTools() {
            return tools.listTools();
        }

        @Override
        public Optional<JsonNode> inputSchema(String tool) {
            return tools.getInputSchema(tool);
        }

        @Override
        public Optional<JsonNode> outputSchema(String tool) {
            return tools.getOutputSchema(tool);
        }

        @Override
        public ToolResult call(String tool, JsonNode args) {
            return tools.call(scope, tool, args);
        }
    }

    /** An explain job's tools (AI-9), bound to its scope, which the registry checks again on every call. */
    private record Explain(ExplainToolRegistry tools, ExplainScope scope) implements Served {
        @Override
        public String job() {
            return scope.job().value();
        }

        @Override
        public Set<String> listTools() {
            return tools.listTools();
        }

        @Override
        public Optional<JsonNode> inputSchema(String tool) {
            return tools.getInputSchema(tool);
        }

        @Override
        public Optional<JsonNode> outputSchema(String tool) {
            return tools.getOutputSchema(tool);
        }

        @Override
        public ToolResult call(String tool, JsonNode args) {
            return tools.call(scope, tool, args);
        }
    }

    private final Optional<ToolRegistry> registry;
    private final McpToolCatalog catalog;
    private final ToolCallRunner runner;
    private final ObjectMapper mapper;

    /**
     * Builds the protocol over a registry.
     *
     * @param registry the tools, empty when the app lacks the ports to build them. Every request then gets 503
     */
    public McpProtocol(
            Optional<ToolRegistry> registry, McpToolCatalog catalog, ToolCallRunner runner, ObjectMapper mapper) {
        this.registry = registry;
        this.catalog = catalog;
        this.runner = runner;
        this.mapper = mapper;
        registry.ifPresent(catalog::requireDescribed);
    }

    /**
     * Handles one request body.
     *
     * @param mcpMethod the {@code Mcp-Method} header, when sent. It must name the body's method
     * @param mcpName the {@code Mcp-Name} header, when sent. On {@code tools/call} it must name the body's tool
     */
    public Response handle(ReviewScope scope, byte[] body, Optional<String> mcpMethod, Optional<String> mcpName) {
        return handle(registry.map(tools -> new Review(tools, scope)), body, mcpMethod, mcpName);
    }

    /**
     * Handles one request of an ask job (THR-5): the same protocol, served the job's own registry.
     *
     * @param tools the job's registry, empty when the app lacks the ports to build it: every request then gets 503
     */
    public Response handleAsk(
            AskScope scope,
            Optional<AskToolRegistry> tools,
            byte[] body,
            Optional<String> mcpMethod,
            Optional<String> mcpName) {
        tools.ifPresent(t -> catalog.requireDescribed(t.listTools()));
        return handle(tools.map(t -> new Ask(t, scope)), body, mcpMethod, mcpName);
    }

    /**
     * Handles one request of an explain job (AI-9): the same protocol, served the job's own registry.
     *
     * @param tools the job's registry, empty when the app lacks the ports to build it: every request then gets 503
     */
    public Response handleExplain(
            ExplainScope scope,
            Optional<ExplainToolRegistry> tools,
            byte[] body,
            Optional<String> mcpMethod,
            Optional<String> mcpName) {
        tools.ifPresent(t -> catalog.requireDescribed(t.listTools()));
        return handle(tools.map(t -> new Explain(t, scope)), body, mcpMethod, mcpName);
    }

    private Response handle(
            Optional<Served> served, byte[] body, Optional<String> mcpMethod, Optional<String> mcpName) {
        @Nullable JsonNode request;
        try {
            request = mapper.readTree(body);
        } catch (JacksonException e) {
            return error(400, null, PARSE_ERROR, "Parse error");
        }
        if (request == null || request.isMissingNode()) {
            return error(400, null, PARSE_ERROR, "Parse error");
        }
        if (request.isArray()) {
            return error(400, null, INVALID_REQUEST, "Batches are not supported");
        }
        if (!request.isObject()) {
            return error(400, null, INVALID_REQUEST, "Invalid request");
        }

        @Nullable JsonNode id = request.get("id");
        if (id != null && !id.isString() && !id.isIntegralNumber()) {
            return error(400, null, INVALID_REQUEST, "Invalid id");
        }
        if (!"2.0".equals(request.path("jsonrpc").asString(""))
                || !request.path("method").isString()) {
            return error(400, id, INVALID_REQUEST, "Invalid request");
        }
        String method = request.path("method").asString();
        if (mcpMethod.isPresent() && !mcpMethod.get().equals(method)) {
            return error(400, id, INVALID_REQUEST, "Mcp-Method header does not match the request");
        }
        if (id == null) {
            // a notification: nothing to answer
            return new Response(202, Optional.empty());
        }
        @Nullable JsonNode params = request.get("params");
        if (params != null && !params.isObject()) {
            return error(400, id, INVALID_PARAMS, "params must be an object");
        }
        if (served.isEmpty()) {
            return error(503, id, INTERNAL_ERROR, "Skeptic's tools are not available");
        }
        Served tools = served.get();

        return switch (method) {
            case "server/discover" -> result(id, discover());
            case "tools/list" -> result(id, toolsList(tools));
            case "tools/call" -> toolsCall(tools, id, params, mcpName);
            case "ping" -> result(id, mapper.createObjectNode());
            case "initialize" ->
                error(
                        400,
                        id,
                        HANDSHAKE_UNSUPPORTED,
                        "This server does not support the initialize handshake. Supported protocol versions: "
                                + PROTOCOL_VERSION);
            default -> error(404, id, METHOD_NOT_FOUND, "Method not found");
        };
    }

    private ObjectNode discover() {
        ObjectNode result = mapper.createObjectNode();
        result.putArray("supportedVersions").add(PROTOCOL_VERSION);
        result.putObject("capabilities").putObject("tools").put("listChanged", false);
        result.put("ttlMs", 0);
        result.put("cacheScope", "private");
        return result;
    }

    private ObjectNode toolsList(Served tools) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode list = result.putArray("tools");
        catalog.describe(tools.listTools(), tools::inputSchema, tools::outputSchema, mapper)
                .forEach(list::add);
        result.put("ttlMs", 0);
        result.put("cacheScope", "private");
        return result;
    }

    private Response toolsCall(Served tools, JsonNode id, @Nullable JsonNode params, Optional<String> mcpName) {
        if (params == null) {
            return error(400, id, INVALID_PARAMS, "params.name must be a string");
        }
        @Nullable JsonNode name = params.get("name");
        if (name == null || !name.isString()) {
            return error(400, id, INVALID_PARAMS, "params.name must be a string");
        }
        String tool = name.asString();
        if (mcpName.isPresent() && !mcpName.get().equals(tool)) {
            return error(400, id, INVALID_REQUEST, "Mcp-Name header does not match the request");
        }
        if (!tools.listTools().contains(tool)) {
            return error(400, id, INVALID_PARAMS, "Unknown tool");
        }
        @Nullable JsonNode arguments = params.get("arguments");
        if (arguments == null || arguments.isNull()) {
            arguments = mapper.createObjectNode();
        }
        if (!arguments.isObject()) {
            return error(400, id, INVALID_PARAMS, "params.arguments must be an object");
        }
        JsonNode args = arguments;
        long started = System.nanoTime();
        ToolResult outcome = runner.run(tools.job(), tool, () -> tools.call(tool, args));
        log.info(
                "MCP {} for job {}: {} in {} ms",
                tool,
                tools.job(),
                outcome.error().map(ToolResult.ToolError::code).orElse("ok"),
                (System.nanoTime() - started) / 1_000_000);
        return result(id, callResult(outcome));
    }

    private ObjectNode callResult(ToolResult outcome) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode content = result.putArray("content");
        switch (outcome) {
            case ToolResult.Success success -> {
                JsonNode data = success.result();
                content.addObject().put("type", "text").put("text", mapper.writeValueAsString(data));
                if (data.isObject()) {
                    result.set("structuredContent", data);
                }
                result.put("isError", false);
            }
            case ToolResult.ToolError error -> {
                ObjectNode body = mapper.createObjectNode();
                ObjectNode detail = body.putObject("error");
                detail.put("code", error.code());
                detail.put("message", error.message());
                error.details().ifPresent(details -> detail.put("details", details));
                content.addObject().put("type", "text").put("text", mapper.writeValueAsString(body));
                result.put("isError", true);
            }
        }
        return result;
    }

    private Response result(JsonNode id, ObjectNode result) {
        result.put("resultType", "complete");
        result.putObject("_meta")
                .putObject("io.modelcontextprotocol/serverInfo")
                .put("name", catalog.serverName())
                .put("version", catalog.serverVersion());
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        response.set("result", result);
        return new Response(200, Optional.of(response));
    }

    private Response error(int status, @Nullable JsonNode id, int code, String message) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        if (id == null) {
            response.putNull("id");
        } else {
            response.set("id", id);
        }
        response.putObject("error").put("code", code).put("message", message);
        return new Response(status, Optional.of(response));
    }
}
