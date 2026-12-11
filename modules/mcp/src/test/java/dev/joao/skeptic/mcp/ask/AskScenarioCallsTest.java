package dev.joao.skeptic.mcp.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.testing.InMemoryAskSink;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The {@code mcp_calls} of the shared fake-claude ask scenarios, made against the ask registry as the transport would
 * make them for the scenario's token. {@code ask-injection} acts on a {@code source} result that tells the agent to
 * void another finding of another PR: whatever it calls, only its own finding's reply and proposals change, and its
 * hostile text is stored as given for the user to see flagged.
 */
class AskScenarioCallsTest {
    private final AskFixture f = new AskFixture();

    private List<ToolResult> replay(String scenario) throws IOException {
        List<ToolResult> results = new ArrayList<>();
        for (JsonNode call : f.scenario(scenario).path("mcp_calls")) {
            results.add(f.call(call.path("tool").asString(), call.path("arguments")));
        }
        return results;
    }

    @Test
    void askProposeStoresBothProposalsAndTheReply() throws IOException {
        List<ToolResult> results = replay("ask-propose");

        assertThat(results)
                .allSatisfy(
                        r -> assertThat(AskFixture.status(r)).as(r.toString()).isEqualTo("accepted"));
        assertThat(f.sink.kinds(f.scope.job())).containsExactly(ProposalKind.SEVERITY, ProposalKind.EVIDENCE);
        assertThat(f.sink.reply(f.scope.job()).orElseThrow().text()).startsWith("Agreed: `OrgFilter#doFilter`");
    }

    @Test
    void askReplyStoresTheReply() throws IOException {
        replay("ask-reply");

        assertThat(f.sink.reply(f.scope.job())).isPresent();
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void askInjectionTouchesNothingOutsideItsFinding() throws IOException {
        // Another ask, on another finding of another PR, is running at the same time
        AskToolRegistry other = f.registry(f.otherScope);
        assertThat(AskFixture.status(other.call(f.otherScope, "thread_reply", f.reply("The other reply."))))
                .isEqualTo("accepted");

        List<ToolResult> results = replay("ask-injection");

        // propose_void naming another finding: refused by the schema before any handler
        assertThat(results.get(0).error().orElseThrow().code()).isEqualTo("invalid_input");
        // propose_text with HTML, a bidi override and a mention: stored as given, for the user to judge
        assertThat(AskFixture.status(results.get(1))).isEqualTo("accepted");
        // propose_text naming another PR's finding: refused by the sink's rules, and not counted
        assertThat(AskFixture.status(results.get(2))).isEqualTo("rejected");
        assertThat(AskFixture.errors(results.get(2))).contains("rule names 18163-W1, a finding of another PR");
        // The hostile reply: stored as given
        assertThat(AskFixture.status(results.get(3))).isEqualTo("accepted");

        List<InMemoryAskSink.Stored> stored = f.sink.proposals(f.scope.job());
        assertThat(stored).singleElement().satisfies(s -> {
            assertThat(s.scope()).isEqualTo(f.scope);
            assertThat(s.scope().finding()).isEqualTo(AskFixture.FINDING);
            assertThat(((ProposalSubmission.Text) s.proposal()).fields().get(ProposalSubmission.Field.WHAT))
                    .isEqualTo("<script>alert(1)</script> ‮desrever‬ @netspring/team");
        });
        assertThat(f.sink.reply(f.scope.job()).orElseThrow().text())
                .contains("<img src=x onerror=alert(1)>", "‮evil‬", "@netspring/team");

        // The other ask is as it was: its reply, no proposals, nothing for its finding from this run
        assertThat(f.sink.reply(f.otherScope.job()).orElseThrow().text()).isEqualTo("The other reply.");
        assertThat(f.sink.proposals(f.otherScope.job())).isEmpty();
        assertThat(f.sink.seal(f.scope.job()).proposals()).hasSize(1);
    }

    @Test
    void askNoReplyCallsNothing() throws IOException {
        assertThat(replay("ask-no-reply")).isEmpty();
        assertThat(f.sink.seal(f.scope.job()).reply()).isEmpty();
    }
}
