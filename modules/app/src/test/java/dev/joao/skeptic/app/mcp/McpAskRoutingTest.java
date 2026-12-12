package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.nav.NavTools;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The transport routes each token to its own tools (THR-5, mcp README "What the transport does"): an ask token is
 * served the ask job's registry, bound to its scope, a review token the review's, and an unknown or revoked one
 * nothing.
 */
class McpAskRoutingTest extends McpHttpTests {

    private static final AskScope ASK = new AskScope(
            JobId.of("01JDTEST0000000000000000AK"),
            SCOPE_A.pr(),
            SCOPE_A.base(),
            SCOPE_A.head(),
            FindingKey.of("01JDTEST0000000000000000F1"),
            "01JDTEST0000000000000000M1");

    @Autowired
    AskRegistries registries;

    private static Set<String> names(JsonNode list) {
        Set<String> names = new HashSet<>();
        list.at("/result/tools").forEach(t -> names.add(t.get("name").asString()));
        return names;
    }

    @Test
    void anAskTokenListsOnlyTheAskTools() {
        BearerToken token = issuer.issueAsk(ASK, Duration.ofMinutes(5));

        Set<String> tools = names(json(post(token, toolsList())));

        // With submit_graph_note, through the ask job's own registry (FIX-38)
        assertThat(tools).isEqualTo(AskTools.TOOLS_WITH_GRAPH_NOTES).contains("submit_graph_note");
        assertThat(tools).doesNotContain("submit_finding", "submit_disposition", "submit_hint", "plan");
        assertThat(registries.of(ASK))
                .get()
                .satisfies(r -> assertThat(r.scope()).isEqualTo(ASK));
    }

    @Test
    void aReviewTokenListsOnlyTheReviewsTools() {
        Set<String> tools = names(json(post(token(SCOPE_A), toolsList())));

        assertThat(tools).contains("submit_finding").containsAll(NavTools.NAV_TOOLS);
        assertThat(tools).doesNotContainAnyElementsOf(AskTools.ASK_ONLY_TOOLS);
    }

    @Test
    void neitherKindCallsTheOthersTools() {
        JsonNode reviewCall = json(post(token(SCOPE_A), toolsCall("thread_reply", args().put("text", "hello"))));
        assertThat(reviewCall.at("/error/message").asString()).isEqualTo("Unknown tool");

        BearerToken ask = issuer.issueAsk(ASK, Duration.ofMinutes(5));
        JsonNode askCall = json(post(ask, toolsCall("submit_hint", args())));
        assertThat(askCall.at("/error/message").asString()).isEqualTo("Unknown tool");

        // An ask tool reaches the sink for the token's own finding only: this one is not in the store, so the sink
        // says so to the agent, as a tool result
        JsonNode reply = callResult(post(ask, toolsCall("thread_reply", args().put("text", "hello"))));
        assertThat(reply.toString()).contains("finding is gone");
    }

    @Test
    void anUnknownOrRevokedAskTokenIsRefused() {
        BearerToken ask = issuer.issueAsk(ASK, Duration.ofMinutes(5));
        assertThat(post(ask, toolsList()).getResponse().getStatus()).isEqualTo(200);

        issuer.revokeAsk(ASK);

        assertThat(post(ask, toolsList()).getResponse().getStatus()).isEqualTo(401);
        assertThat(post("Bearer " + "x".repeat(43), toolsList()).getResponse().getStatus())
                .isEqualTo(401);
    }

    @Test
    void theRegistryOfAJobIsBuiltOnceAndOnlyForItsScope() {
        var first = registries.of(ASK).orElseThrow();
        assertThat(registries.of(ASK)).containsSame(first);
        AskScope other = new AskScope(
                JobId.of("01JDTEST0000000000000000AM"), ASK.pr(), ASK.base(), ASK.head(), ASK.finding(), ASK.message());
        assertThat(registries.of(other).orElseThrow()).isNotSameAs(first);
    }
}
