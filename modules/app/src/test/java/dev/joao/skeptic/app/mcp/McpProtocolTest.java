package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The protocol over hand-written tools: failures become tool errors, never stack traces. */
class McpProtocolTest {

    private final McpJson json = new McpJson();
    private final ToolCallRunner runner = new ToolCallRunner(Duration.ofMillis(300), 1);
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        runner.close();
    }

    @Test
    void theTokensScopeIsTheOnlyScopeToolsSee() {
        StubRegistry registry = new StubRegistry()
                .with(
                        "facts",
                        (scope, args) -> ToolResult.success(json.mapper()
                                .createObjectNode()
                                .put("pr", scope.pr().value())));

        JsonNode result = call(protocol(registry), "facts", "{\"pr\":2}");

        assertThat(registry.scopes).containsExactly(SCOPE_A);
        assertThat(result.at("/structuredContent/pr").asInt()).isEqualTo(1);
    }

    @Test
    void anExceptionBecomesAToolErrorWithoutTheCause() {
        StubRegistry registry = new StubRegistry().with("facts", (scope, args) -> {
            throw new IllegalStateException("secret detail at /Users/someone/.ssh/id_rsa");
        });

        JsonNode result = call(protocol(registry), "facts", "{}");

        assertThat(result.get("isError").asBoolean()).isTrue();
        String text = result.toString();
        assertThat(text).contains(ToolCallRunner.INTERNAL);
        assertThat(text).doesNotContain("secret detail", "IllegalStateException", "at dev.joao", ".java:");
    }

    @Test
    void aSlowToolTimesOut() {
        StubRegistry registry = new StubRegistry().with("facts", (scope, args) -> {
            await(release);
            return ToolResult.success(json.mapper().createObjectNode());
        });

        long started = System.nanoTime();
        JsonNode result = call(protocol(registry), "facts", "{}");
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.get("isError").asBoolean()).isTrue();
        assertThat(result.toString()).contains(ToolCallRunner.TIMEOUT);
        assertThat(elapsedMs).isBetween(250L, 5_000L);
    }

    @Test
    void callsOverTheCapAreBusyUntilASlotFrees() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        StubRegistry registry = new StubRegistry()
                .with("github_pr", (scope, args) -> {
                    entered.countDown();
                    awaitIgnoringInterrupts(release);
                    return ToolResult.success(json.mapper().createObjectNode());
                })
                .with(
                        "github_checks",
                        (scope, args) -> ToolResult.success(json.mapper().createObjectNode()));
        McpProtocol protocol = protocol(registry);

        // times out, but ignores the interrupt and keeps its slot
        assertThat(call(protocol, "github_pr", "{}").toString()).contains(ToolCallRunner.TIMEOUT);
        assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(call(protocol, "github_checks", "{}").toString()).contains(ToolCallRunner.BUSY);

        release.countDown();
        JsonNode after = null;
        for (int i = 0; i < 50 && (after == null || after.get("isError").asBoolean()); i++) {
            Thread.sleep(20);
            after = call(protocol, "github_checks", "{}");
        }
        assertThat(after.get("isError").asBoolean()).isFalse();
    }

    @Test
    void withoutToolsEveryRequestIs503() {
        McpProtocol protocol =
                new McpProtocol(Optional.empty(), McpToolCatalog.fromContract(json.mapper()), runner, json.mapper());

        McpProtocol.Response list =
                protocol.handle(SCOPE_A, bytes(McpHttpTests.toolsList()), Optional.empty(), Optional.empty());
        McpProtocol.Response call = protocol.handle(
                SCOPE_A,
                bytes(McpHttpTests.toolsCall("github_pr", McpHttpTests.args())),
                Optional.empty(),
                Optional.empty());

        assertThat(list.status()).isEqualTo(503);
        assertThat(call.status()).isEqualTo(503);
        assertThat(list.body().orElseThrow().at("/error/code").asInt()).isEqualTo(McpProtocol.INTERNAL_ERROR);
    }

    @Test
    void aRegistryToolTheContractDoesNotDescribeFailsConstruction() {
        StubRegistry registry = new StubRegistry().with("undocumented", (scope, args) -> ToolResult.error("x", "y"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> protocol(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("undocumented");
    }

    private McpProtocol protocol(StubRegistry registry) {
        return new McpProtocol(
                Optional.of(registry), McpToolCatalog.fromContract(json.mapper()), runner, json.mapper());
    }

    private JsonNode call(McpProtocol protocol, String tool, String arguments) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                + "\",\"arguments\":" + arguments + "}}";
        McpProtocol.Response response = protocol.handle(SCOPE_A, bytes(body), Optional.empty(), Optional.empty());
        assertThat(response.status()).isEqualTo(200);
        return response.body().orElseThrow().get("result");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (latch.getCount() > 0 && System.nanoTime() < deadline) {
            try {
                latch.await(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                // keeps running, as a handler that ignores interrupts would
            }
        }
    }
}
