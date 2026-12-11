package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.array;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.errors;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** {@code submit_finding}: one test per validation rule of DESIGN §8.2, each asserting the fix-it message. */
final class SubmitFindingToolTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(false);

    private ToolResult call(ObjectNode args) {
        return registry.call(f.scope, "submit_finding", args);
    }

    private ToolResult withAnchor(ObjectNode anchor) {
        ObjectNode args = f.finding();
        array(args, "anchors").removeAll().add(anchor);
        return call(args);
    }

    private ToolResult withFlowStep(ObjectNode step) {
        ObjectNode args = f.finding();
        array(args, "flow").removeAll().add(step);
        return call(args);
    }

    @Test
    void acceptsAValidFindingAndStoresItThroughTheSink() {
        JsonNode out = out(call(f.finding()));

        assertThat(out.path("status").asString()).isEqualTo("accepted");
        FindingView stored =
                f.findings.finding(FindingKey.of(out.path("key").asString())).orElseThrow();
        assertThat(stored.fileId()).contains(SubmitFixture.W1_NEW);
        assertThat(stored.severity()).isEqualTo(Severity.WARNING);
        assertThat(stored.anchors()).singleElement().satisfies(a -> {
            assertThat(a.commit()).isEqualTo(f.scope.head());
            assertThat(a.lines()).isEqualTo(LineRange.line(3));
            assertThat(a.role()).isEqualTo(AnchorRole.PRIMARY);
        });
        assertThat(f.submissions.calls)
                .singleElement()
                .isEqualTo(new FindingSubmission(
                        SubmitFixture.W1_NEW,
                        Severity.WARNING,
                        "b overflows",
                        Introduced.INTRODUCED,
                        java.util.List.of(new dev.joao.skeptic.core.finding.AnchorInput(
                                Side.HEAD,
                                RepoPath.of("src/Svc.java"),
                                LineRange.line(3),
                                "  long b;",
                                AnchorRole.PRIMARY)),
                        java.util.List.of(new dev.joao.skeptic.core.finding.FlowStep(
                                Optional.empty(),
                                Optional.of(RepoPath.of("src/Svc.java")),
                                OptionalInt.of(5),
                                "read here",
                                false))));
    }

    // ID format

    @Test
    void idNotMatchingTheFormatIsRefusedByTheValidationBlock() {
        ToolResult r = call(f.finding().put("id", "W1"));
        assertThat(r.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("validation_error");
            assertThat(e.details())
                    .hasValueSatisfying(d -> assertThat(d).contains("id").contains("pattern"));
        });
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void idForAnotherPrIsRejectedWithTheCorrectedId() {
        assertThat(errors(call(f.finding().put("id", "999-W1"))))
                .containsExactly("id 999-W1 is for PR 999, but this review is of PR 101. Use 101-W1");
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void idWhoseNumberOverflowsIsRejected() {
        assertThat(errors(call(f.finding().put("id", "101-W99999999999"))))
                .containsExactly("id \"101-W99999999999\" is not a finding id. Use <PR>-<letter><n> with letter B, W, S"
                        + " or N, e.g. 101-W1");
    }

    @Test
    void newIdMustCarryTheLetterOfItsSeverity() {
        assertThat(errors(call(f.finding().put("severity", "blocker"))))
                .containsExactly("id 101-W1 has letter W, but severity is blocker. A new finding's letter is its"
                        + " severity: use 101-B<n>, as in the review file");
    }

    @Test
    void previousIdKeepsItsLetterWhenTheSeverityChanges() {
        ObjectNode args = f.finding().put("id", "101-W2").put("severity", "blocker");
        assertThat(out(call(args)).path("status").asString()).isEqualTo("accepted");
    }

    @Test
    void blankTitleIsRejected() {
        assertThat(errors(call(f.finding().put("title", "   "))))
                .containsExactly("title is blank. Use the finding's title from the review file");
    }

    @Test
    void aTitleWithALineBreakIsRefusedByTheContractAndByTheHandler() {
        // A second line would read as the block's next line, a field included, wherever the title is written back
        var handler = new dev.joao.skeptic.mcp.internal.submit.SubmitFindingHandler(
                f.submissions,
                f.git,
                f.git,
                f.mapper,
                new dev.joao.skeptic.mcp.internal.submit.FindingQuota(10, job -> Set.of()));

        assertThat(call(f.finding().put("title", "X\n- **Where:** Evil.java:1")))
                .isInstanceOfSatisfying(
                        ToolResult.ToolError.class,
                        e -> assertThat(e.details())
                                .hasValueSatisfying(d -> assertThat(d).contains("does not match the regex pattern")));
        for (String title : new String[] {"X\n- **Where:** Evil.java:1", "X\rY", "X\u2028Y", "X\u0085Y"}) {
            assertThat(errors(handler.execute(f.scope, f.finding().put("title", title))))
                    .as(title)
                    .containsExactly(
                            "title has a line break. Use the finding's title from the review file, which is one line");
        }
        assertThat(out(handler.execute(f.scope, f.finding().put("title", "A `String`\tkey")))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
    }

    @Test
    void theContractsTitlePatternRefusesALineBreak() throws java.io.IOException {
        var tools = new tools.jackson.databind.ObjectMapper()
                .readTree(java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/mcp-tools.json")))
                .path("tools");
        String pattern = "";
        for (var tool : tools) {
            if (tool.path("name").asString().equals("submit_finding")) {
                pattern = tool.path("inputSchema")
                        .path("properties")
                        .path("title")
                        .path("pattern")
                        .asString();
            }
        }
        java.util.regex.Pattern title = java.util.regex.Pattern.compile(pattern);

        assertThat(title.matcher("Settings key is a `String`").find()).isTrue();
        assertThat(title.matcher("X\n- **Where:** Evil.java:1").find()).isFalse();
        assertThat(title.matcher("X\u2028Y").find()).isFalse();
    }

    // Anchors exist at their commit and side, with matching quoted text

    @Test
    void quotedTextThatDoesNotMatchIsRejectedWithTheActualText() {
        assertThat(errors(withAnchor(f.primary(3, "  int b;"))))
                .containsExactly("anchor 1: line 3 of \"src/Svc.java\" at HEAD reads \"  long b;\", not \"  int b;\"."
                        + " Quote the exact lines, joined with \\n, or fix start and end");
    }

    @Test
    void multiLineQuotedTextIsComparedJoinedWithNewlines() {
        ObjectNode ok = f.anchor("HEAD", "src/Svc.java", 2, 3, "  int a;\n  long b;", "primary");
        assertThat(out(withAnchor(ok)).path("status").asString()).isEqualTo("accepted");

        ObjectNode bad = f.anchor("HEAD", "src/Svc.java", 2, 3, "  int a;  long b;", "primary");
        assertThat(errors(withAnchor(bad)))
                .containsExactly("anchor 1: lines 2-3 of \"src/Svc.java\" at HEAD read \"  int a;\\n  long b;\", not"
                        + " \"  int a;  long b;\". Quote the exact lines, joined with \\n, or fix start and end");
    }

    @Test
    void quotedTextMissingCarriageReturnsGetsACrlfHint() {
        ObjectNode anchor = f.anchor("HEAD", "src/Crlf.txt", 1, 1, "one", "related");
        assertThat(errors(withAnchorPlusPrimary(anchor)))
                .containsExactly(
                        "anchor 2: line 1 of \"src/Crlf.txt\" at HEAD reads \"one\\r\", not \"one\". The file has"
                                + " CRLF line endings: keep the \\r at the end of each quoted line");
    }

    private ToolResult withAnchorPlusPrimary(ObjectNode related) {
        ObjectNode args = f.finding();
        array(args, "anchors").add(related);
        return call(args);
    }

    @Test
    void anchorOnAFileMissingAtItsSideSaysWhichSideHasIt() {
        ObjectNode anchor = f.anchor("HEAD", "src/Old.java", 1, 1, "class Old {}", "related");
        assertThat(errors(withAnchorPlusPrimary(anchor)))
                .containsExactly(
                        "anchor 2: \"src/Old.java\" does not exist at HEAD. It exists at BASE: set side to BASE");
    }

    @Test
    void anchorOnAFileMissingAtBothSidesPointsToTheSearchTools() {
        ObjectNode anchor = f.anchor("BASE", "src/Nope.java", 1, 1, "x", "related");
        assertThat(errors(withAnchorPlusPrimary(anchor)))
                .containsExactly(
                        "anchor 2: \"src/Nope.java\" does not exist at BASE. Check the path with the source or grep"
                                + " tool");
    }

    @Test
    void anchorPastTheEndOfTheFileGivesTheLineCount() {
        assertThat(errors(withAnchor(f.anchor("HEAD", "src/Svc.java", 40, 41, "x", "primary"))))
                .containsExactly("anchor 1: lines 40-41 of \"src/Svc.java\" at HEAD are past the end of the file, which"
                        + " has 7 lines");
    }

    @Test
    void theEmptyStringAfterTheFinalNewlineIsNotALine() {
        assertThat(errors(withAnchor(f.anchor("HEAD", "src/Svc.java", 8, 8, "", "primary"))))
                .containsExactly("anchor 1: line 8 of \"src/Svc.java\" at HEAD is past the end of the file, which has 7"
                        + " lines");
    }

    @Test
    void anchorStartAfterEndIsRejected() {
        assertThat(errors(withAnchor(f.anchor("HEAD", "src/Svc.java", 4, 3, "x", "primary"))))
                .containsExactly(
                        "anchor 1: start 4 is after end 3. Give the first line as start and the last line as" + " end");
    }

    @Test
    void anchorPathThatEscapesTheRepositoryIsRejected() {
        assertThat(errors(withAnchor(f.anchor("HEAD", "../etc/passwd", 1, 1, "root", "primary"))))
                .singleElement()
                .satisfies(e -> assertThat(e)
                        .startsWith("anchor 1: path \"../etc/passwd\" is not a repository path (")
                        .endsWith("). Use the path from the repository root, as git prints it, e.g."
                                + " src/main/java/Foo.java"));
        assertThat(f.git.calls).noneMatch(c -> c.contains("passwd"));
    }

    @Test
    void optionLikeAnchorPathIsRejectedBeforeGitIsAsked() {
        assertThat(errors(withAnchor(f.anchor("HEAD", "--output=x", 1, 1, "x", "primary"))))
                .singleElement()
                .satisfies(e -> assertThat(e).startsWith("anchor 1: path \"--output=x\" is not a repository path"));
        assertThat(f.git.calls).noneMatch(c -> c.contains("--output"));
    }

    @Test
    void anchorOnABinaryFileIsRejected() {
        ObjectNode anchor = f.anchor("HEAD", "bin/blob.bin", 1, 1, "a", "related");
        assertThat(errors(withAnchorPlusPrimary(anchor)))
                .containsExactly("anchor 2: \"bin/blob.bin\" at HEAD is a binary file. Anchor lines of a text file");
    }

    @Test
    void anchorOnAnOversizedFileIsRejected() {
        ObjectNode anchor = f.anchor("HEAD", "gen/Huge.txt", 1, 1, "x", "related");
        assertThat(errors(withAnchorPlusPrimary(anchor)))
                .containsExactly("anchor 2: \"gen/Huge.txt\" at HEAD is 2097153 bytes, over the 2097152 byte limit for"
                        + " anchors. Anchor a smaller file");
    }

    @Test
    void lineNumberBeyondIntRangeIsRejected() {
        ObjectNode anchor = f.primary(3, "  long b;");
        anchor.put("end", 99_999_999_999L);
        assertThat(errors(withAnchor(anchor)))
                .containsExactly("anchor 1: end 99999999999 is not a line number. Lines start at 1");
    }

    @Test
    void baseAnchorsAreReadAtTheMergeBase() {
        ObjectNode anchor = f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;", "primary");
        assertThat(out(withAnchor(anchor)).path("status").asString()).isEqualTo("accepted");
    }

    @Test
    void baseMeansTheMergeBaseNotTheBaseBranchTip() {
        // B is the merge-base. The base branch moved on to C, which changed line 3, while the PR (D) branched from B
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("A", java.util.List.of(), java.util.Map.of("S.java", "class S {\n  int x;\n}\n"))
                .commit("B", java.util.List.of("A"), java.util.Map.of("S.java", "class S {\n  int x;\n  int y;\n}\n"))
                .commit("C", java.util.List.of("B"), java.util.Map.of("S.java", "class S {\n  int x;\n  int z;\n}\n"))
                .commit("D", java.util.List.of("B"), java.util.Map.of("S.java", "class S {\n  int x;\n  long y;\n}\n"))
                .build());
        ToolRegistry r = new ToolRegistryImpl();
        var sink = new dev.joao.skeptic.core.testing.InMemoryFindings(
                git, git, new dev.joao.skeptic.core.id.UlidGenerator(new dev.joao.skeptic.core.testing.MutableClock()));
        SubmitTools.register(r, sink, f.proposals, git, git, f.mapper);
        ReviewScope scope = new ReviewScope(f.scope.job(), f.scope.pr(), git.sha("C"), git.sha("D"), Set.of());
        ObjectNode args = f.finding();
        array(args, "anchors").removeAll().add(f.anchor("BASE", "S.java", 3, 3, "  int y;", "primary"));
        array(args, "flow").removeAll();

        assertThat(out(r.call(scope, "submit_finding", args)).path("status").asString())
                .isEqualTo("accepted");

        array(args, "anchors").removeAll().add(f.anchor("BASE", "S.java", 3, 3, "  int z;", "primary"));
        assertThat(errors(r.call(scope, "submit_finding", args)))
                .containsExactly(
                        "anchor 1: line 3 of \"S.java\" at BASE reads \"  int y;\", not \"  int z;\". Quote the"
                                + " exact lines, joined with \\n, or fix start and end");
    }

    // The primary anchor is inside the diff unless introduced=pre-existing

    @Test
    void exactlyOnePrimaryAnchorIsRequired() {
        ObjectNode args = f.finding();
        array(args, "anchors").add(f.primary(1, "class Svc {"));
        assertThat(errors(call(args)))
                .contains("anchors: 2 are primary, but exactly one must be. Mark the anchor where the problem is as"
                        + " primary and the others as related");

        assertThat(errors(withAnchor(f.anchor("HEAD", "src/Svc.java", 3, 3, "  long b;", "related"))))
                .containsExactly("anchors: 0 are primary, but exactly one must be. Mark the anchor where the problem"
                        + " is as primary and the others as related");
    }

    @Test
    void primaryAnchorOutsideTheDiffListsTheChangedLines() {
        assertThat(errors(withAnchor(f.primary(1, "class Svc {"))))
                .containsExactly(
                        "anchor 1 is the primary anchor, but line 1 of \"src/Svc.java\" at HEAD is not changed by"
                                + " this PR. Changed lines at HEAD: 3. Anchor the primary on a changed line, or set introduced"
                                + " to pre-existing");
    }

    @Test
    void contextLinesOfAHunkDoNotCountAsChanged() {
        // Line 2 is shown as context around the change on line 3
        assertThat(errors(withAnchor(f.primary(2, "  int a;"))))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("line 2 of \"src/Svc.java\" at HEAD is not changed by this PR"));
    }

    @Test
    void primaryAnchorOnAnUnchangedFileIsRejected() {
        ObjectNode anchor = f.anchor("HEAD", "src/Crlf.txt", 1, 1, "one\r", "primary");
        assertThat(errors(withAnchor(anchor)))
                .containsExactly(
                        "anchor 1 is the primary anchor, but \"src/Crlf.txt\" is not changed by this PR. Anchor"
                                + " the primary on a changed line, or set introduced to pre-existing");
    }

    @Test
    void primaryAnchorAtBaseMustTouchARemovedLine() {
        ObjectNode anchor = f.anchor("BASE", "src/Svc.java", 1, 1, "class Svc {", "primary");
        assertThat(errors(withAnchor(anchor)))
                .containsExactly(
                        "anchor 1 is the primary anchor, but line 1 of \"src/Svc.java\" at BASE is not changed by"
                                + " this PR. Changed lines at BASE: 3. Anchor the primary on a changed line, or set introduced"
                                + " to pre-existing");
    }

    @Test
    void primaryAnchorOnAnAddedFileIsInsideTheDiff() {
        ObjectNode args = f.finding();
        array(args, "anchors").removeAll().add(f.anchor("HEAD", "src/New.java", 1, 1, "class New {}", "primary"));
        assertThat(out(call(args)).path("status").asString()).isEqualTo("accepted");
    }

    @Test
    void fileWithOnlyAdditionsSuggestsTheHeadSide() {
        ObjectNode anchor = f.anchor("BASE", "src/Grow.java", 1, 1, "a", "primary");
        assertThat(errors(withAnchor(anchor)))
                .containsExactly(
                        "anchor 1 is the primary anchor, but line 1 of \"src/Grow.java\" at BASE is not changed by"
                                + " this PR. No line of \"src/Grow.java\" changes at BASE, try side HEAD. Anchor the primary on a"
                                + " changed line, or set introduced to pre-existing");
    }

    @Test
    void preExistingFindingMayAnchorOutsideTheDiff() {
        ObjectNode args = f.finding().put("introduced", "pre-existing");
        array(args, "anchors").removeAll().add(f.primary(1, "class Svc {"));
        assertThat(out(call(args)).path("status").asString()).isEqualTo("accepted");
    }

    @Test
    void relatedAnchorsMayBeOutsideTheDiff() {
        ObjectNode related = f.anchor("HEAD", "src/Svc.java", 1, 1, "class Svc {", "related");
        assertThat(out(withAnchorPlusPrimary(related)).path("status").asString())
                .isEqualTo("accepted");
    }

    // Flow nodes resolve

    @Test
    void flowStepOnAMissingFileIsRejected() {
        ObjectNode step =
                f.mapper.createObjectNode().put("path", "src/Nope.java").put("note", "x");
        assertThat(errors(withFlowStep(step)))
                .containsExactly(
                        "flow step 1: \"src/Nope.java\" exists at neither HEAD nor BASE. Check the path with the"
                                + " source or grep tool");
    }

    @Test
    void flowStepLinePastTheEndIsRejected() {
        ObjectNode step = f.mapper
                .createObjectNode()
                .put("path", "src/Svc.java")
                .put("line", 70)
                .put("note", "x");
        assertThat(errors(withFlowStep(step)))
                .containsExactly("flow step 1: line 70 is past the end of \"src/Svc.java\" at HEAD, which has 7 lines");
    }

    @Test
    void flowStepOnAFileDeletedByThePrResolvesAtBase() {
        ObjectNode step = f.mapper
                .createObjectNode()
                .put("path", "src/Old.java")
                .put("line", 1)
                .put("note", "was");
        assertThat(out(withFlowStep(step)).path("status").asString()).isEqualTo("accepted");
        ObjectNode far = f.mapper
                .createObjectNode()
                .put("path", "src/Old.java")
                .put("line", 2)
                .put("note", "was");
        assertThat(errors(withFlowStep(far)))
                .containsExactly("flow step 1: line 2 is past the end of \"src/Old.java\" at BASE, which has 1 line");
    }

    @Test
    void flowStepWithNeitherPathNorSymbolIsRejected() {
        ObjectNode step = f.mapper.createObjectNode().put("note", "somewhere");
        assertThat(errors(withFlowStep(step)))
                .containsExactly("flow step 1 names neither a path nor a symbol. Give the file path, the symbol id or"
                        + " both");
    }

    @Test
    void flowStepWithALineButNoPathIsRejected() {
        ObjectNode step = f.mapper
                .createObjectNode()
                .put("symbol", "Svc#run()")
                .put("line", 4)
                .put("note", "x");
        assertThat(errors(withFlowStep(step)))
                .containsExactly("flow step 1 has a line but no path. Give the path the line belongs to");
    }

    @Test
    void flowStepSymbolMustBeASymbolId() {
        ObjectNode step = f.mapper.createObjectNode().put("symbol", "Svc run").put("note", "x");
        assertThat(errors(withFlowStep(step)))
                .containsExactly("flow step 1: symbol \"Svc run\" is not a symbol id. Use fqn or"
                        + " fqn#method(paramErasures), e.g. io.netspring.Foo#bar(java.lang.String,int)");
    }

    @Test
    void flowStepWithASymbolIsStored() {
        ObjectNode step = f.mapper.createObjectNode().put("symbol", "Svc#run()").put("note", "entry");
        assertThat(out(withFlowStep(step)).path("status").asString()).isEqualTo("accepted");
        FindingSubmission sent = (FindingSubmission) f.submissions.calls.getFirst();
        assertThat(sent.flow()).singleElement().satisfies(s -> {
            assertThat(s.symbol()).contains(SymbolId.of("Svc#run()"));
            assertThat(s.computed()).isFalse();
        });
    }

    @Test
    void flowStepPathThatEscapesTheRepositoryIsRejected() {
        ObjectNode step = f.mapper.createObjectNode().put("path", "/etc/passwd").put("note", "x");
        assertThat(errors(withFlowStep(step)))
                .singleElement()
                .satisfies(e -> assertThat(e).startsWith("flow step 1: path \"/etc/passwd\" is not a repository path"));
    }

    // Errors

    @Test
    void everyProblemIsReportedInOneAnswer() {
        ObjectNode args = f.finding().put("id", "999-W1").put("title", " ");
        array(args, "anchors").removeAll().add(f.primary(3, "wrong"));
        array(args, "flow").removeAll().add(f.mapper.createObjectNode().put("note", "x"));
        assertThat(errors(call(args))).hasSize(4);
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void sinkRejectionsAreReturnedToTheAgent() {
        // The sink has its own rules: a scope whose PR the handler accepts but the sink sees differently cannot
        // happen, so use a sink that rejects everything
        ToolRegistry rejecting = new dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl();
        SubmitTools.register(
                rejecting,
                new dev.joao.skeptic.core.finding.SubmissionSink() {
                    @Override
                    public dev.joao.skeptic.core.finding.SubmissionResult submitFinding(
                            ReviewScope scope, FindingSubmission submission) {
                        return new dev.joao.skeptic.core.finding.SubmissionResult.Rejected(
                                java.util.List.of("stored copy is newer"));
                    }

                    @Override
                    public dev.joao.skeptic.core.finding.SubmissionResult submitDisposition(
                            ReviewScope scope, dev.joao.skeptic.core.finding.DispositionSubmission submission) {
                        throw new AssertionError();
                    }

                    @Override
                    public dev.joao.skeptic.core.finding.SubmissionResult submitHint(
                            ReviewScope scope, dev.joao.skeptic.core.finding.HintSubmission submission) {
                        throw new AssertionError();
                    }

                    @Override
                    public int discardDrafts(dev.joao.skeptic.core.job.JobId job) {
                        throw new AssertionError();
                    }
                },
                f.proposals,
                f.git,
                f.git,
                f.mapper);
        assertThat(errors(rejecting.call(f.scope, "submit_finding", f.finding())))
                .containsExactly("stored copy is newer");
    }

    @Test
    void unknownCommitsInTheScopeAreAToolErrorNotACrash() {
        ReviewScope broken = new ReviewScope(
                f.scope.job(),
                f.scope.pr(),
                CommitSha.of("1111111111111111111111111111111111111111"),
                f.scope.head(),
                Set.of());
        ToolResult r = registry.call(broken, "submit_finding", f.finding());
        assertThat(r.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("unavailable"));
        assertThat(f.submissions.calls).isEmpty();
    }
}
