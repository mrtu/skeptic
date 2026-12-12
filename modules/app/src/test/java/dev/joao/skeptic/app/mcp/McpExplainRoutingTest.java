package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.ExplainTools;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The transport routes an explain token to its own tools (AI-9): the explain job's registry, bound to its scope, and
 * nothing of a review's or an ask's. A review or ask token never reaches {@code submit_explanation}, and a revoked
 * explain token reaches nothing.
 */
class McpExplainRoutingTest extends McpHttpTests {

    private static final ExplainScope EXPLAIN = new ExplainScope(
            JobId.of("01JDTEST0000000000000000EX"),
            SCOPE_A.pr(),
            SCOPE_A.base(),
            SCOPE_A.head(),
            Map.of("S1", Set.of("com.example.Svc#run()")));

    @Autowired
    ExplainRegistries registries;

    @Autowired
    ExplainSink sink;

    private static Set<String> names(JsonNode list) {
        Set<String> names = new HashSet<>();
        list.at("/result/tools").forEach(t -> names.add(t.get("name").asString()));
        return names;
    }

    private ObjectNode explanation(String story, String symbol) {
        ObjectNode args = args();
        ObjectNode entry =
                args.putArray("stories").addObject().put("story", story).put("flowSummary", "The flow.");
        entry.putArray("stageNotes").addObject().put("symbol", symbol).put("note", "A note.");
        return args;
    }

    @Test
    void anExplainTokenListsOnlyTheExplainTools() {
        BearerToken token = issuer.issueExplain(EXPLAIN, Duration.ofMinutes(5));

        Set<String> tools = names(json(post(token, toolsList())));

        // With submit_graph_note, through the explain job's own registry (FIX-38)
        assertThat(tools).isEqualTo(ExplainTools.toolsWithGraphNotes()).contains("submit_graph_note");
        assertThat(tools)
                .doesNotContain(
                        "submit_finding", "submit_hint", "thread_reply", "propose_void", "plan", "github_pr", "ci_log");
        assertThat(registries.of(EXPLAIN))
                .get()
                .satisfies(r -> assertThat(r.scope()).isEqualTo(EXPLAIN));
    }

    @Test
    void noOtherKindCallsSubmitExplanationAndAnExplainTokenCallsNoOtherKindsTools() {
        JsonNode reviewCall = json(post(token(SCOPE_A), toolsCall("submit_explanation", explanation("S1", "x"))));
        assertThat(reviewCall.at("/error/message").asString()).isEqualTo("Unknown tool");

        BearerToken ask = issuer.issueAsk(
                new AskScope(
                        JobId.of("01JDTEST0000000000000000AK"),
                        SCOPE_A.pr(),
                        SCOPE_A.base(),
                        SCOPE_A.head(),
                        FindingKey.of("01JDTEST0000000000000000F1"),
                        "01JDTEST0000000000000000M1"),
                Duration.ofMinutes(5));
        JsonNode askCall = json(post(ask, toolsCall("submit_explanation", explanation("S1", "x"))));
        assertThat(askCall.at("/error/message").asString()).isEqualTo("Unknown tool");

        BearerToken explain = issuer.issueExplain(EXPLAIN, Duration.ofMinutes(5));
        for (String tool : Set.of("submit_hint", "thread_reply", "overlay_flow")) {
            JsonNode call = json(post(explain, toolsCall(tool, args())));
            assertThat(call.at("/error/message").asString()).as(tool).isEqualTo("Unknown tool");
        }
        assertThat(sink.seal(EXPLAIN.job())).isEmpty();
    }

    @Test
    void submitExplanationKeepsTheTokensJobsExplanation() {
        JobId job = JobId.of("01JDTEST0000000000000000EY");
        ExplainScope scope = new ExplainScope(job, EXPLAIN.pr(), EXPLAIN.base(), EXPLAIN.head(), EXPLAIN.stories());
        BearerToken token = issuer.issueExplain(scope, Duration.ofMinutes(5));

        JsonNode result =
                callResult(post(token, toolsCall("submit_explanation", explanation("S1", "com.example.Svc#run()"))));

        assertThat(result.toString()).contains("accepted");
        assertThat(sink.seal(job)).get().satisfies(e -> assertThat(e.notes()).isEqualTo(1));
    }

    @Test
    void aRevokedExplainTokenIsRefused() {
        BearerToken token = issuer.issueExplain(EXPLAIN, Duration.ofMinutes(5));
        assertThat(post(token, toolsList()).getResponse().getStatus()).isEqualTo(200);

        issuer.revokeExplain(EXPLAIN);

        assertThat(post(token, toolsList()).getResponse().getStatus()).isEqualTo(401);
    }
}
