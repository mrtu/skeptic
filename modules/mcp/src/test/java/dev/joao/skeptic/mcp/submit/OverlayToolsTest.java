package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.reasons;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code overlay_finding}, {@code overlay_learn}, {@code overlay_flow} and {@code overlay_flag}: hidden until the
 * overlay flag is on, then validated and stored as proposals with a queued or rejected answer.
 */
final class OverlayToolsTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(true);

    private ObjectNode finding() {
        ObjectNode args = f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("kind", "bug")
                .put("severity", "high")
                .put("summary", "a is read before it is set");
        args.putArray("evidence")
                .addObject()
                .put("path", "src/Svc.java")
                .put("line", 5)
                .put("note", "read");
        return args;
    }

    private ObjectNode learn() {
        ObjectNode args = f.mapper.createObjectNode().put("module", "polymon").put("question", "Where is b set?");
        args.putArray("files").add("src/Svc.java").add("src/Old.java");
        return args;
    }

    private ObjectNode flow() {
        ObjectNode args = f.mapper.createObjectNode().put("module", "polymon").put("question", "How does run work?");
        ArrayNode steps = args.putArray("steps");
        steps.addObject().put("file", "src/Svc.java").put("note", "start");
        steps.addObject().put("symbol", "Svc#run()").put("note", "then");
        return args;
    }

    private ObjectNode flag() {
        return f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("symbol", "Svc#run()")
                .put("note", "copies b into a, see src/Svc.java:5");
    }

    @Test
    void overlayToolsAreNotRegisteredByDefault() {
        ToolRegistry plain = new dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl();
        SubmitTools.register(plain, f.submissions, f.proposals, f.git, f.git, f.mapper);
        assertThat(plain.listTools()).isEqualTo(SubmitTools.SUBMIT_TOOLS);
        assertThat(f.registry(false).listTools()).isEqualTo(SubmitTools.SUBMIT_TOOLS);

        ToolResult r = plain.call(f.scope, "overlay_finding", finding());
        assertThat(r.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("tool_not_found"));
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void overlayToolsAreRegisteredWhenTheFlagIsOn() {
        assertThat(registry.listTools())
                .containsExactlyInAnyOrder(
                        "submit_finding",
                        "submit_disposition",
                        "submit_hint",
                        "overlay_finding",
                        "overlay_learn",
                        "overlay_flow",
                        "overlay_flag");
    }

    @Test
    void eachToolQueuesItsProposalWithTheToolInputUnchanged() throws Exception {
        record Case(String tool, ObjectNode args, ProposalKind kind) {}
        var cases = java.util.List.of(
                new Case("overlay_finding", finding(), ProposalKind.FINDING),
                new Case("overlay_learn", learn(), ProposalKind.LEARN),
                new Case("overlay_flow", flow(), ProposalKind.FLOW),
                new Case("overlay_flag", flag(), ProposalKind.FLAG));
        int n = 0;
        for (Case c : cases) {
            n++;
            JsonNode out = out(registry.call(f.scope, c.tool(), c.args()));
            assertThat(out.path("status").asString()).as(c.tool()).isEqualTo("queued");
            assertThat(out.path("id").asString()).isEqualTo("proposal-" + n);
            OverlayProposal stored = f.proposalStore.queued().get(n - 1);
            assertThat(stored.kind()).isEqualTo(c.kind());
            assertThat(stored.job()).isEqualTo(Optional.of(f.scope.job()));
            assertThat(stored.module()).isEqualTo("polymon");
            assertThat(f.mapper.readTree(stored.payloadJson())).isEqualTo(c.args());
        }
    }

    @Test
    void sinkRejectionIsReturnedWithItsReason() {
        ToolResult r = registry.call(f.scope, "overlay_flag", flag().put("module", "firewatch"));
        assertThat(reasons(r)).containsExactly("unknown overlay module: firewatch");
    }

    @Test
    void blankModuleIsRejected() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("module", " "))))
                .containsExactly("module is blank. Give the overlay module that owns the code");
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void optionLikeModuleIsRejected() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("module", "--repo=/tmp"))))
                .containsExactly("module \"--repo=/tmp\" is not a module name. Give the overlay module name, e.g. as"
                        + " the overlay tool shows it");
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void overlayFindingEvidenceMustExistAtItsSide() {
        ObjectNode args = finding();
        ((ArrayNode) args.get("evidence"))
                .removeAll()
                .addObject()
                .put("path", "src/New.java")
                .put("line", 1);
        assertThat(reasons(registry.call(f.scope, "overlay_finding", args)))
                .containsExactly(
                        "evidence 1: \"src/New.java\" does not exist at BASE. Evidence must cite code that exists"
                                + " at the PR base, which the overlay describes");

        ((ArrayNode) args.get("evidence"))
                .removeAll()
                .addObject()
                .put("path", "src/Svc.java")
                .put("line", 9);
        assertThat(reasons(registry.call(f.scope, "overlay_finding", args)))
                .containsExactly("evidence 1: line 9 is past the end of \"src/Svc.java\" at BASE, which has 7 lines");

        ((ArrayNode) args.get("evidence"))
                .removeAll()
                .addObject()
                .put("path", "src/New.java")
                .put("line", 1)
                .put("side", "HEAD");
        assertThat(out(registry.call(f.scope, "overlay_finding", args))
                        .path("status")
                        .asString())
                .isEqualTo("queued");
    }

    @Test
    void overlayFindingEvidencePathMustBeARepositoryPath() {
        ObjectNode args = finding();
        ((ArrayNode) args.get("evidence"))
                .removeAll()
                .addObject()
                .put("path", "../../.ssh/id_rsa")
                .put("line", 1);
        assertThat(reasons(registry.call(f.scope, "overlay_finding", args)))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .startsWith("evidence 1: path \"../../.ssh/id_rsa\" is not a repository" + " path"));
        assertThat(f.git.calls).noneMatch(c -> c.contains("ssh"));
    }

    @Test
    void overlayFindingSummaryMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_finding", finding().put("summary", " "))))
                .containsExactly("summary is blank. Say what the defect is");
    }

    @Test
    void overlayFindingLimitsComeFromTheValidationBlock() {
        ToolResult r = registry.call(f.scope, "overlay_finding", finding().put("summary", "x".repeat(301)));
        assertThat(r.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        ToolResult sev = registry.call(f.scope, "overlay_finding", finding().put("severity", "critical"));
        assertThat(sev.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void learnFilesMustBeRepositoryPathsListedOnce() {
        ObjectNode args = learn();
        ((ArrayNode) args.get("files")).add("src/Svc.java").add("/etc/passwd");
        assertThat(reasons(registry.call(f.scope, "overlay_learn", args)))
                .hasSize(2)
                .anySatisfy(
                        r -> assertThat(r).isEqualTo("files: entry 3 repeats \"src/Svc.java\". List each file once"))
                .anySatisfy(r -> assertThat(r).startsWith("files: \"/etc/passwd\" is not a repository path"));
    }

    @Test
    void learnQuestionMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_learn", learn().put("question", ""))))
                .containsExactly("question is blank. Give the question the files answer");
    }

    @Test
    void flowStepsMustNameAFileOrASymbol() {
        ObjectNode args = flow();
        ((ArrayNode) args.get("steps")).addObject().put("note", "nowhere");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", args)))
                .containsExactly("step 3 names neither a file nor a symbol. Give the file, the symbol id or both");
    }

    @Test
    void flowStepFileAndSymbolMustBeWellFormed() {
        ObjectNode args = flow();
        ((ArrayNode) args.get("steps"))
                .addObject()
                .put("file", "a/../b")
                .put("symbol", "-x y")
                .put("note", "n");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", args)))
                .hasSize(2)
                .anySatisfy(r -> assertThat(r).startsWith("step 3: file \"a/../b\" is not a repository path"))
                .anySatisfy(r -> assertThat(r)
                        .isEqualTo("step 3: symbol \"-x y\" is not a symbol id. Use fqn or fqn#method(paramErasures)"));
    }

    @Test
    void flowNeedsTwoStepsByTheValidationBlock() {
        ObjectNode args = flow();
        ((ArrayNode) args.get("steps")).remove(1);
        assertThat(registry.call(f.scope, "overlay_flow", args).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
    }

    @Test
    void flowQuestionMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_flow", flow().put("question", "  "))))
                .containsExactly("question is blank. Give the question the flow answers");
    }

    @Test
    void flagSymbolMustBeASymbolId() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("symbol", "not a symbol"))))
                .containsExactly("symbol \"not a symbol\" is not a symbol id. Use fqn or fqn#method(paramErasures),"
                        + " e.g. io.netspring.Foo#bar(java.lang.String,int)");
    }

    @Test
    void flagNoteMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("note", ""))))
                .containsExactly("note is blank. Say what the code actually does, with file:line evidence");
    }
}
