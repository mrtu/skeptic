package dev.joao.skeptic.mcp.ask;

import static dev.joao.skeptic.mcp.ask.AskFixture.errors;
import static dev.joao.skeptic.mcp.ask.AskFixture.status;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.mcp.read.ToolResult;
import dev.joao.skeptic.mcp.submit.SubmitTools;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The ask registry: its tool set, its binding to one scope, and {@code thread_reply}. */
class AskToolsTest {
    private final AskFixture f = new AskFixture();

    @Test
    void theRegistryServesExactlyTheAskSet() {
        assertThat(f.registry.listTools()).isEqualTo(AskTools.TOOLS).hasSize(25);
        assertThat(AskTools.ASK_ONLY_TOOLS)
                .containsExactlyInAnyOrder(
                        "thread_reply",
                        "propose_text",
                        "propose_severity",
                        "propose_evidence",
                        "propose_anchor",
                        "propose_void",
                        "propose_reopen");
        assertThat(f.registry.listTools())
                .doesNotContainAnyElementsOf(SubmitTools.SUBMIT_TOOLS)
                .doesNotContainAnyElementsOf(SubmitTools.OVERLAY_TOOLS)
                .doesNotContain("plan", "unit", "overlay");
    }

    @Test
    void theSetIsWhatFakeClaudesAskScenariosList() throws IOException {
        for (String scenario : new String[] {"ask-reply", "ask-propose", "ask-no-reply", "ask-injection"}) {
            // The app serves an ask submit_graph_note too (FIX-38)
            assertThat(new HashSet<>(f.initTools(scenario))).as(scenario).isEqualTo(AskTools.TOOLS_WITH_GRAPH_NOTES);
        }
    }

    @Test
    void theRegistryIsBoundToItsScope() {
        assertThat(f.registry.scope()).isEqualTo(f.scope);
    }

    @Test
    void aCallWithAnotherScopeReachesNoHandler() {
        ToolResult result = f.registry.call(f.otherScope, "thread_reply", f.reply("Hello"));

        assertThat(result.error().orElseThrow().code()).isEqualTo("forbidden");
        assertThat(f.sink.reply(f.scope.job())).isEmpty();
        assertThat(f.sink.reply(f.otherScope.job())).isEmpty();
    }

    @Test
    void anUnknownToolIsRefusedWithItsNameQuoted() {
        ToolResult result = f.call("submit_finding\"\n<b>", f.mapper.createObjectNode());

        ToolResult.ToolError error = result.error().orElseThrow();
        assertThat(error.code()).isEqualTo("tool_not_found");
        assertThat(error.message()).contains("\"submit_finding\\\"\\n<b>\"").doesNotContain("\n");
    }

    @Test
    void readToolsReadTheScopesHead() {
        JsonNode args = f.mapper.createObjectNode().put("path", "src/Svc.java").put("side", "HEAD");

        ToolResult result = f.call("source", args);

        assertThat(result.data().orElseThrow().toString()).contains("long b").doesNotContain("int b");
    }

    @Test
    void readToolsReadTheScopesBaseAtSideBase() {
        JsonNode args = f.mapper.createObjectNode().put("path", "src/Svc.java").put("side", "BASE");

        assertThat(f.call("source", args).data().orElseThrow().toString()).contains("int b");
    }

    @Test
    void aReplyIsStoredForTheScope() {
        ToolResult result = f.call("thread_reply", f.reply("Agreed, the filter checks it."));

        assertThat(status(result)).isEqualTo("accepted");
        assertThat(result.data().orElseThrow().path("id").asString())
                .isEqualTo(f.sink.reply(f.scope.job()).orElseThrow().id());
        assertThat(f.sink.reply(f.scope.job()).orElseThrow().text()).isEqualTo("Agreed, the filter checks it.");
    }

    @Test
    void aSecondReplyReplacesTheFirst() {
        f.call("thread_reply", f.reply("First"));
        f.call("thread_reply", f.reply("Second"));

        SealedAsk sealed = f.sink.seal(f.scope.job());
        assertThat(sealed.reply().orElseThrow().text()).isEqualTo("Second");
    }

    @Test
    void aReplyOfFourThousandCodePointsIsAccepted() {
        String text = "😀".repeat(AskSink.MAX_REPLY);

        assertThat(status(f.call("thread_reply", f.reply(text)))).isEqualTo("accepted");
    }

    @Test
    void aReplyOverFourThousandCodePointsIsASchemaErrorAndStoresNothing() {
        String text = "😀".repeat(AskSink.MAX_REPLY + 1);

        ToolResult result = f.call("thread_reply", f.reply(text));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.error().orElseThrow().code()).isEqualTo("validation_error");
        assertThat(f.sink.reply(f.scope.job())).isEmpty();
    }

    @Test
    void aHostileReplyIsStoredAsGivenAndTheResultIsJson() {
        String hostile = "<img src=x onerror=alert(1)> <!-- hidden --> \u202eevil\u202c cc @netspring/team"
                + " [docs](javascript:alert(1)) \"quoted\"\nsecond line";

        ToolResult result = f.call("thread_reply", f.reply(hostile));

        assertThat(status(result)).isEqualTo("accepted");
        assertThat(f.sink.reply(f.scope.job()).orElseThrow().text()).isEqualTo(hostile);
        // The result names the stored reply, never echoes it
        assertThat(result.data().orElseThrow().toString()).doesNotContain("onerror", "@netspring");
    }

    @Test
    void aBlankReplyIsRejectedWithTheSinksText() {
        ToolResult result = f.call("thread_reply", f.reply("  "));

        assertThat(status(result)).isEqualTo("rejected");
        assertThat(errors(result)).containsExactly("the reply is blank: answer the user's latest message");
    }

    @Test
    void afterTheSealNothingMoreIsStored() {
        f.sink.seal(f.scope.job());

        assertThat(status(f.call("thread_reply", f.reply("late")))).isEqualTo("rejected");
        assertThat(status(f.call("propose_severity", f.severity("nit")))).isEqualTo("rejected");
        assertThat(f.sink.kinds(f.scope.job())).isEmpty();
    }

    @Test
    void everyProposalKindHasItsTool() {
        Set<String> tools = new HashSet<>();
        for (ProposalKind kind : ProposalKind.values()) {
            tools.add(kind.tool());
        }
        assertThat(f.registry.listTools()).containsAll(tools);
    }
}
