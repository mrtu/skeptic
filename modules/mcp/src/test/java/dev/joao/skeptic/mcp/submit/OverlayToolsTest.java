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

    /** A version 1 flow (overlay format P4): entry point, then steps by symbol id with their edges. */
    private ObjectNode flow() {
        ObjectNode args = f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("name", "Run the service")
                .put("question", "How does run work?");
        args.putObject("entry").put("id", "web.Api#post()").put("kind", "REST");
        ArrayNode steps = args.putArray("steps");
        steps.addObject()
                .put("id", "Svc#run()")
                .put("edge", "call")
                .put("file", "src/Svc.java")
                .put("line", 4)
                .put("endLine", 5)
                .put("note", "start");
        steps.addObject()
                .put("id", "Svc#store()")
                .put("edge", "via")
                .put("via", "Wrap#sync(java.lang.Runnable)")
                .put("note", "then");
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
    void flowStepsNeedAnIdAndAnEdgeByTheSchema() {
        ObjectNode noEdge = flow();
        ((ArrayNode) noEdge.get("steps")).addObject().put("id", "Svc#run()").put("note", "no edge");
        assertThat(registry.call(f.scope, "overlay_flow", noEdge).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));

        ObjectNode oldForm = flow();
        ((ArrayNode) oldForm.get("steps"))
                .addObject()
                .put("symbol", "Svc#run()")
                .put("note", "the form before v1");
        assertThat(registry.call(f.scope, "overlay_flow", oldForm).error())
                .as("a step with symbol and no id is the old form")
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));

        ObjectNode noEntry = flow();
        noEntry.remove("entry");
        assertThat(registry.call(f.scope, "overlay_flow", noEntry).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void flowEdgesAndEntryKindsComeFromTheValidationBlock() {
        ObjectNode edge = flow();
        ((ObjectNode) edge.get("steps").get(0)).put("edge", "calls");
        assertThat(registry.call(f.scope, "overlay_flow", edge).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        ObjectNode kind = flow();
        ((ObjectNode) kind.get("entry")).put("kind", "CRON");
        assertThat(registry.call(f.scope, "overlay_flow", kind).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        ObjectNode note = flow();
        ((ObjectNode) note.get("steps").get(0)).put("note", "x".repeat(201));
        assertThat(registry.call(f.scope, "overlay_flow", note).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void flowIdsAndFilesMustBeWellFormed() {
        ObjectNode args = flow();
        ((ObjectNode) args.get("entry")).put("id", "-x y");
        ((ArrayNode) args.get("steps"))
                .addObject()
                .put("id", "--help")
                .put("edge", "call")
                .put("file", "a/../b");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", args)))
                .hasSize(3)
                .anySatisfy(r -> assertThat(r)
                        .isEqualTo("entry: id \"-x y\" is not a symbol id. Use fqn or fqn#method(paramErasures), e.g."
                                + " io.netspring.Foo#bar(java.lang.String,int)"))
                .anySatisfy(r -> assertThat(r).startsWith("step 3: id \"--help\" is not a symbol id"))
                .anySatisfy(r -> assertThat(r).startsWith("step 3: file \"a/../b\" is not a repository path"));
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void flowStepFilesMustExistAtHeadOrBaseWithOrWithoutTheLeadingSlash() {
        ObjectNode gone = flow();
        ((ObjectNode) gone.get("steps").get(0)).put("file", "/src/Gone.java");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", gone)))
                .containsExactly("step 1: \"src/Gone.java\" exists at neither HEAD nor BASE. Check the path with the"
                        + " source or grep tool");

        ObjectNode slash = flow();
        ((ObjectNode) slash.get("steps").get(0)).put("file", "/src/Svc.java");
        assertThat(out(registry.call(f.scope, "overlay_flow", slash))
                        .path("status")
                        .asString())
                .isEqualTo("queued");
    }

    @Test
    void viaNamesTheWrapperOfAViaEdgeOnly() {
        ObjectNode missing = flow();
        ((ObjectNode) missing.get("steps").get(1)).remove("via");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", missing)))
                .containsExactly("step 2: a via edge names its wrapper in via");

        ObjectNode extra = flow();
        ((ObjectNode) extra.get("steps").get(0)).put("via", "Wrap#sync(java.lang.Runnable)");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", extra)))
                .containsExactly("step 1: via is only for a via edge");

        ObjectNode bad = flow();
        ((ObjectNode) bad.get("steps").get(1)).put("via", "not a symbol");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", bad)))
                .singleElement()
                .satisfies(r -> assertThat(r).startsWith("step 2: via \"not a symbol\" is not a symbol id"));
    }

    @Test
    void citedLinesAreARange() {
        ObjectNode backwards = flow();
        ((ObjectNode) backwards.get("steps").get(0)).put("line", 5).put("endLine", 4);
        assertThat(reasons(registry.call(f.scope, "overlay_flow", backwards)))
                .containsExactly("step 1: endLine 4 is before line 5");

        ObjectNode endOnly = flow();
        ((ObjectNode) endOnly.get("steps").get(0)).remove("line");
        assertThat(reasons(registry.call(f.scope, "overlay_flow", endOnly)))
                .containsExactly("step 1: endLine needs line");
    }

    @Test
    void flowNeedsOneStepByTheValidationBlock() {
        ObjectNode args = flow();
        ((ArrayNode) args.get("steps")).removeAll();
        assertThat(registry.call(f.scope, "overlay_flow", args).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        ObjectNode one = flow();
        ((ArrayNode) one.get("steps")).remove(1);
        assertThat(out(registry.call(f.scope, "overlay_flow", one))
                        .path("status")
                        .asString())
                .isEqualTo("queued");
    }

    @Test
    void flowNameMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_flow", flow().put("name", "  "))))
                .containsExactly("name is blank. Say what the flow does, e.g. Save an experiment");
        assertThat(registry.call(f.scope, "overlay_flow", flow().put("name", ""))
                        .error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
    }

    @Test
    void theQuestionIsOptional() {
        ObjectNode args = flow();
        args.remove("question");
        assertThat(out(registry.call(f.scope, "overlay_flow", args))
                        .path("status")
                        .asString())
                .isEqualTo("queued");
    }

    @Test
    void flagSymbolMustBeASymbolId() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("symbol", "not a symbol"))))
                .containsExactly("symbol \"not a symbol\" is not a symbol id. Use fqn or fqn#method(paramErasures),"
                        + " e.g. io.netspring.Foo#bar(java.lang.String,int)");
    }

    @Test
    void flagNoteMustNotBeBlank() {
        assertThat(reasons(registry.call(f.scope, "overlay_flag", flag().put("note", "  "))))
                .containsExactly("note is blank. Say what the code actually does, with file:line evidence");
        assertThat(registry.call(f.scope, "overlay_flag", flag().put("note", ""))
                        .error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
    }

    @Test
    void theFlagsContractSaysItsEvidenceIsStructured() {
        String description = dev.joao.skeptic.mcp.internal.schema.ToolContract.tools(f.mapper)
                .get("overlay_flag")
                .path("description")
                .asString();
        assertThat(description).contains("file:line or file:a-b").contains("structured evidence");
    }
}
