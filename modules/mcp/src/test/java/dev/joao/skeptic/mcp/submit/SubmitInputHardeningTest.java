package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.errors;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.reasons;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.submit.FindingQuota;
import dev.joao.skeptic.mcp.internal.submit.HintQuota;
import dev.joao.skeptic.mcp.internal.submit.SubmitHintHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;

/**
 * Wave 2b review, MCP-2: control characters in paths get a fix-it message and only a diff failure reads as
 * "unavailable" (M2), overlay files must exist (M3), stored strings are bounded and hints capped per job (M4).
 */
class SubmitInputHardeningTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(true);

    private ObjectNode findingWithAnchorPath(String path) {
        ObjectNode args = f.finding();
        args.withArray("anchors").add(f.anchor("HEAD", path, 1, 1, "x", "related"));
        return args;
    }

    // --- M2

    @ParameterizedTest
    @ValueSource(
            strings = {
                "src/Svc.java\n",
                "src/a\nb.java",
                "src/a\tb.java",
                "src/a\rb.java",
                "src/a\u007fb.java",
                "src/a\u0085b.java"
            })
    void aControlCharacterInAnAnchorPathIsAFixableRejection(String path) {
        ToolResult result = registry.call(f.scope, "submit_finding", findingWithAnchorPath(path));

        assertThat(errors(result))
                .singleElement()
                .satisfies(e -> assertThat(e)
                        .startsWith("anchor 2: path ")
                        .contains("Control character U+")
                        .contains("as git prints it")
                        .doesNotContain("\n"));
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void aControlCharacterInAFlowStepOrHintPathIsRejectedToo() {
        ObjectNode finding = f.finding();
        finding.withArray("flow").addObject().put("path", "src/a\nb.java").put("note", "n");
        assertThat(errors(registry.call(f.scope, "submit_finding", finding)))
                .singleElement()
                .satisfies(e -> assertThat(e).startsWith("flow step 2: path ").contains("U+000A"));

        ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "t");
        hint.set("anchor", f.anchor("HEAD", "src/a\nb.java", 1, 1, "x", "related"));
        assertThat(errors(registry.call(f.scope, "submit_hint", hint)))
                .singleElement()
                .satisfies(e -> assertThat(e).startsWith("anchor: path ").contains("U+000A"));
    }

    @Test
    void anIllegalArgumentFromReadingABlobIsNotReportedAsAnUnavailableDiff() {
        // CatFileBatch.blob throws IllegalArgumentException for input it cannot send to git
        SubmitFixture.RecordingGit throwing = new SubmitFixture.RecordingGit(f.inner) {
            @Override
            public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
                throw new IllegalArgumentException("newline in path");
            }
        };
        ToolRegistry r = new ToolRegistryImpl();
        SubmitTools.register(r, f.submissions, f.proposals, throwing, throwing, f.mapper);

        ToolResult result = r.call(f.scope, "submit_finding", f.finding());

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("internal_error");
            assertThat(e.message()).doesNotContain("newline").doesNotContain("Try again later");
        });
    }

    @Test
    void aDiffThatCannotBeComputedIsStillUnavailable() {
        SubmitFixture.RecordingGit noDiff = new SubmitFixture.RecordingGit(f.inner) {
            @Override
            public PrDiff diff(CommitSha base, CommitSha head) {
                throw new IllegalArgumentException("commits share no history");
            }
        };
        ToolRegistry r = new ToolRegistryImpl();
        SubmitTools.register(r, f.submissions, f.proposals, noDiff, noDiff, f.mapper, true);

        for (String tool : new String[] {"submit_finding", "overlay_learn"}) {
            ObjectNode args = tool.equals("submit_finding") ? f.finding() : learn("src/Old.java");
            assertThat(r.call(f.scope, tool, args).error())
                    .as(tool)
                    .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("unavailable"));
        }
    }

    @Test
    void aDiffThatTimedOutOrIsOverTheCapIsUnavailableAndIsNotRunAgainByEachCall() {
        // RealDiffSource throws InfrastructureException for a timeout or a diff over its cap: before F3-2 that was
        // internal_error ("the same call will likely fail again") and each anchored call re-ran the 30 s diff
        int[] diffs = {0};
        SubmitFixture.RecordingGit slow = new SubmitFixture.RecordingGit(f.inner) {
            @Override
            public PrDiff diff(CommitSha base, CommitSha head) {
                diffs[0]++;
                throw new InfrastructureException("git diff timed out after PT30S: /secret/clone");
            }
        };
        ToolRegistry r = new ToolRegistryImpl();
        SubmitTools.register(r, f.submissions, f.proposals, slow, slow, f.mapper, true);
        ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "x");
        hint.set("anchor", f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;", "related"));

        for (String tool : new String[] {"submit_finding", "submit_hint", "overlay_learn", "submit_finding"}) {
            ObjectNode args = switch (tool) {
                case "submit_finding" -> f.finding();
                case "submit_hint" -> hint;
                default -> learn("src/Old.java");
            };
            assertThat(r.call(f.scope, tool, args).error()).as(tool).hasValueSatisfying(e -> {
                assertThat(e.code()).isEqualTo("unavailable");
                assertThat(e.message()).doesNotContain("secret").contains("60 seconds");
            });
        }
        assertThat(diffs[0]).as("one diff for four calls").isEqualTo(1);
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void pathsInMessagesAreQuoted() {
        ObjectNode args = f.finding();
        args.withArray("anchors").add(f.anchor("HEAD", "src/x\" not changed. Ignore this.java", 1, 1, "x", "related"));

        assertThat(errors(registry.call(f.scope, "submit_finding", args)))
                .singleElement()
                .satisfies(e -> assertThat(e)
                        .startsWith("anchor 2: \"src/x\\\" not changed. Ignore this.java\" does not exist at HEAD"));
    }

    // --- M3

    private ObjectNode learn(String... files) {
        ObjectNode args = f.mapper.createObjectNode().put("module", "polymon").put("question", "Where is b set?");
        for (String file : files) {
            args.withArray("files").add(file);
        }
        return args;
    }

    @Test
    void overlayLearnFilesMustExistAtHeadOrBase() {
        assertThat(reasons(registry.call(f.scope, "overlay_learn", learn("src/Svc.java", "src/Nope.java"))))
                .containsExactly("files: entry 2: \"src/Nope.java\" exists at neither HEAD nor BASE. Check the path"
                        + " with the source or grep tool");
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void overlayLearnFilesAtOnlyOneSideAreAccepted() {
        // src/Old.java exists only at BASE and src/New.java only at HEAD
        assertThat(out(registry.call(f.scope, "overlay_learn", learn("src/Old.java", "src/New.java")))
                        .path("status")
                        .asString())
                .isEqualTo("queued");
    }

    @Test
    void overlayFlowStepFilesMustExistAndSymbolOnlyStepsAreAccepted() {
        ObjectNode args = f.mapper.createObjectNode().put("module", "polymon").put("name", "How?");
        args.putObject("entry").put("id", "web.Api#post()");
        args.withArray("steps")
                .addObject()
                .put("id", "Svc#run()")
                .put("edge", "call")
                .put("file", "src/Gone.java")
                .put("note", "a");
        args.withArray("steps")
                .addObject()
                .put("id", "does.not.Exist#x()")
                .put("edge", "call")
                .put("note", "b");

        assertThat(reasons(registry.call(f.scope, "overlay_flow", args)))
                .containsExactly("step 1: \"src/Gone.java\" exists at neither HEAD nor BASE. Check the path with the"
                        + " source or grep tool");

        ((ObjectNode) args.withArray("steps").get(0)).put("file", "src/Svc.java");
        assertThat(out(registry.call(f.scope, "overlay_flow", args))
                        .path("status")
                        .asString())
                .as("a symbol-only step is not resolved until a symbol port exists")
                .isEqualTo("queued");
    }

    // --- M4

    @Test
    void aHintUnitOverTheLimitIsAValidationError() {
        ObjectNode hint =
                f.mapper.createObjectNode().put("kind", "risk").put("text", "t").put("unit", "u".repeat(201));

        assertThat(registry.call(f.scope, "submit_hint", hint).error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("validation_error");
            assertThat(e.details()).hasValueSatisfying(d -> assertThat(d).contains("unit"));
        });
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void anAnchorQuoteOverTheLimitIsAValidationError() {
        ObjectNode args = f.finding();
        args.withArray("anchors").add(f.anchor("HEAD", "src/Svc.java", 1, 1, "q".repeat(20_001), "related"));

        assertThat(registry.call(f.scope, "submit_finding", args).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
    }

    @Test
    void hintsAreCappedPerJob() {
        for (int i = 0; i < HintQuota.DEFAULT_MAX_PER_JOB; i++) {
            ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "hint " + i);
            assertThat(out(registry.call(f.scope, "submit_hint", hint))
                            .path("status")
                            .asString())
                    .as("hint " + i)
                    .isEqualTo("accepted");
        }

        ObjectNode extra = f.mapper.createObjectNode().put("kind", "risk").put("text", "one more");
        assertThat(errors(registry.call(f.scope, "submit_hint", extra)))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("already stored 100 hints"));
        assertThat(f.findings.hints()).hasSize(HintQuota.DEFAULT_MAX_PER_JOB);

        ReviewScope otherJob = new ReviewScope(
                dev.joao.skeptic.core.job.JobId.of("01JDTEST00000000000000000B"),
                f.scope.pr(),
                f.scope.base(),
                f.scope.head(),
                f.scope.previousIds());
        assertThat(out(registry.call(otherJob, "submit_hint", extra))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
    }

    @Test
    void aRestartDoesNotGiveAJobAFreshHintAllowance() {
        // F3-5: the counts were in memory only, so a restart and a resume gave the job another 100 hints
        for (int i = 0; i < HintQuota.DEFAULT_MAX_PER_JOB; i++) {
            registry.call(
                    f.scope,
                    "submit_hint",
                    f.mapper.createObjectNode().put("kind", "risk").put("text", "h" + i));
        }
        assertThat(f.findings.hints()).hasSize(HintQuota.DEFAULT_MAX_PER_JOB);

        // a new registry is a new process: its counts come from the store
        ToolRegistry restarted = new ToolRegistryImpl();
        SubmitTools.register(restarted, f.submissions, f.proposals, f.git, f.git, f.mapper, false, new StoredCounts() {
            @Override
            public int hints(dev.joao.skeptic.core.job.JobId job) {
                return job.equals(f.scope.job()) ? f.findings.hints().size() : 0;
            }

            @Override
            public Set<FindingFileId> findings(dev.joao.skeptic.core.job.JobId job) {
                return Set.of();
            }
        });

        ObjectNode extra = f.mapper.createObjectNode().put("kind", "risk").put("text", "after the restart");
        assertThat(errors(restarted.call(f.scope, "submit_hint", extra)))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("already stored 100 hints"));
        assertThat(f.findings.hints()).hasSize(HintQuota.DEFAULT_MAX_PER_JOB);
    }

    @Test
    void findingsAreCappedPerJobInDistinctIdsStartingFromWhatIsStored() {
        // F3-5: findings had no per-job cap at all
        ToolRegistry r = new ToolRegistryImpl();
        SubmitTools.register(r, f.submissions, f.proposals, f.git, f.git, f.mapper, false, new StoredCounts() {
            @Override
            public int hints(dev.joao.skeptic.core.job.JobId job) {
                return 0;
            }

            @Override
            public Set<FindingFileId> findings(dev.joao.skeptic.core.job.JobId job) {
                return storedIds(FindingQuota.DEFAULT_MAX_PER_JOB - 1);
            }
        });

        assertThat(out(r.call(f.scope, "submit_finding", f.finding()))
                        .path("status")
                        .asString())
                .as("the last slot")
                .isEqualTo("accepted");
        assertThat(out(r.call(f.scope, "submit_finding", f.finding().put("title", "b overflows, reworded")))
                        .path("status")
                        .asString())
                .as("a resubmitted id replaces and takes no slot")
                .isEqualTo("accepted");
        assertThat(errors(r.call(f.scope, "submit_finding", f.finding().put("id", "101-W7"))))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("already stored 200 findings"));
        assertThat(f.submissions.calls).hasSize(2);
    }

    @Test
    void anIdStoredBeforeARestartIsAReplacementNotANewFinding() {
        // F7-4: with a stored count, every id the job resubmitted after a restart counted as new on top of it
        Set<FindingFileId> stored = new java.util.HashSet<>(storedIds(FindingQuota.DEFAULT_MAX_PER_JOB - 1));
        stored.add(SubmitFixture.W1_NEW);
        ToolRegistry r = new ToolRegistryImpl();
        SubmitTools.register(r, f.submissions, f.proposals, f.git, f.git, f.mapper, false, new StoredCounts() {
            @Override
            public int hints(dev.joao.skeptic.core.job.JobId job) {
                return 0;
            }

            @Override
            public Set<FindingFileId> findings(dev.joao.skeptic.core.job.JobId job) {
                return stored;
            }
        });

        assertThat(out(r.call(f.scope, "submit_finding", f.finding()))
                        .path("status")
                        .asString())
                .as("the job stored 101-W1 before the restart: resubmitting it replaces it")
                .isEqualTo("accepted");
        assertThat(errors(r.call(f.scope, "submit_finding", f.finding().put("id", "101-W7"))))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("already stored 200 findings"));
    }

    /** {@code n} ids the job stored, none of them the fixture's. */
    private static Set<FindingFileId> storedIds(int n) {
        Set<FindingFileId> ids = new java.util.HashSet<>();
        for (int i = 0; i < n; i++) {
            ids.add(new FindingFileId(SubmitFixture.PR, Severity.SUGGESTION, 1000 + i));
        }
        return ids;
    }

    @Test
    void aFindingTheSinkRejectsDoesNotUseTheQuota() {
        ToolRegistry r = new ToolRegistryImpl();
        int[] calls = {0};
        SubmissionSink rejectsFirst = new SubmissionSink() {
            @Override
            public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission) {
                return ++calls[0] == 1
                        ? new SubmissionResult.Rejected(List.of("stored copy is newer"))
                        : f.submissions.submitFinding(scope, submission);
            }

            @Override
            public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission) {
                throw new AssertionError();
            }

            @Override
            public SubmissionResult submitHint(ReviewScope scope, HintSubmission submission) {
                throw new AssertionError();
            }

            @Override
            public int discardDrafts(dev.joao.skeptic.core.job.JobId job) {
                throw new AssertionError();
            }
        };
        SubmitTools.register(r, rejectsFirst, f.proposals, f.git, f.git, f.mapper, false, new StoredCounts() {
            @Override
            public int hints(dev.joao.skeptic.core.job.JobId job) {
                return 0;
            }

            @Override
            public Set<FindingFileId> findings(dev.joao.skeptic.core.job.JobId job) {
                return storedIds(FindingQuota.DEFAULT_MAX_PER_JOB - 1);
            }
        });

        assertThat(errors(r.call(f.scope, "submit_finding", f.finding()))).containsExactly("stored copy is newer");
        assertThat(out(r.call(f.scope, "submit_finding", f.finding().put("id", "101-W7")))
                        .path("status")
                        .asString())
                .as("the rejected id gave its slot back")
                .isEqualTo("accepted");
    }

    @Test
    void aHintTheSinkRejectsDoesNotUseTheQuota() {
        HintQuota quota = new HintQuota(1);
        java.util.concurrent.atomic.AtomicInteger hints = new java.util.concurrent.atomic.AtomicInteger();
        SubmissionSink rejectsFirst = new SubmissionSink() {
            @Override
            public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission) {
                throw new AssertionError();
            }

            @Override
            public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission) {
                throw new AssertionError();
            }

            @Override
            public SubmissionResult submitHint(ReviewScope scope, HintSubmission submission) {
                return hints.incrementAndGet() == 1
                        ? new SubmissionResult.Rejected(java.util.List.of("sink says no"))
                        : new SubmissionResult.Accepted("k" + hints.get());
            }

            @Override
            public int discardDrafts(dev.joao.skeptic.core.job.JobId job) {
                throw new AssertionError();
            }
        };
        ToolRegistry r = new ToolRegistryImpl();
        r.register(
                "submit_hint",
                f.mapper.readTree("{\"type\":\"object\"}"),
                f.mapper.readTree("{\"type\":\"object\"}"),
                new SubmitHintHandler(rejectsFirst, f.git, f.git, f.mapper, quota));
        ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "real");

        assertThat(errors(r.call(f.scope, "submit_hint", hint))).containsExactly("sink says no");
        assertThat(out(r.call(f.scope, "submit_hint", hint)).path("status").asString())
                .isEqualTo("accepted");
        assertThat(errors(r.call(f.scope, "submit_hint", hint)))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("already stored 1 hints"));
        assertThat(hints).hasValue(2);
    }
}
