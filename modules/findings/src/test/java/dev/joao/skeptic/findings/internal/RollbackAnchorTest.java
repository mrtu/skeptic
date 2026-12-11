package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.store.TestDatabase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * "Revert to here" compares the anchor then, re-mapped to the head, with the anchor now (finding-threads §5.1, THR
 * review T2-4): a re-review that only carried the anchor plans nothing. The reviewer's {@code
 * ScratchRollbackAnchorTest}, made a regression test. The repository is {@link MergerAnchoringTest}'s.
 */
class RollbackAnchorTest {
    private static final PrNumber PR = PrNumber.of(401);
    private static final String A = "src/A.java";

    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit git = InMemoryGit.of(repo());
    private final CommitSha m0 = git.sha("m0");
    private final CommitSha h1 = git.sha("h1");
    private final CommitSha h2 = git.sha("h2");

    @AfterEach
    void close() {
        db.close();
    }

    private static RepoSpec repo() {
        String a0 = IntStream.rangeClosed(1, 20).mapToObj(i -> "a" + i + "\n").collect(Collectors.joining());
        String a1 = a0.replace("a5\n", "a5 changed\n");
        // Three lines on top: a5 moves to line 8 at h2
        String a2 = "top1\ntop2\ntop3\n" + a1.replace("a15\n", "a15 edited\n");
        return RepoSpec.builder()
                .commit("m0", List.of(), Map.of(A, a0))
                .change("h1", "m0", Map.of(A, a1))
                .change("h2", "h1", Map.of(A, a2))
                .build();
    }

    private void review(CommitSha head, String line, boolean rereview) {
        JobId job = JobId.of(ids.next());
        String newer = rereview
                ? "### 2026-03-05 - re-review @ `" + head.hex().substring(0, 10)
                        + "` (skill 2026-09-09) - Request Changes\n\nSecond pass.\n\n"
                        + "| ID | Disposition | Rationale |\n|---|---|---|\n| 401-W1 | Open | Still there |\n\n"
                : "";
        String text = "# PR #401 Review - Anchors\n\n| Review metadata | |\n|---|---|\n| PR | #401 |\n"
                + "| Reviewed at head | `" + head.hex() + "` |\n| Base SHA | `" + m0.hex() + "` |\n"
                + "| Skill version | 2026-09-09 |\n| Verdict | Request Changes |\n\n## Findings\n\n"
                + "#### Warnings (should fix)\n\n##### 401-W1 - Something on A\n- **Where:** `" + A + ":" + line
                + "`\n- **Raised:** 2026-03-01 · **Status:** Open\n- **What:** w\n- **Failure:** f\n- **Rule:** r\n\n"
                + "## Review log\n\n" + newer + "### 2026-03-01 - initial review @ `"
                + h1.hex().substring(0, 10)
                + "` (skill 2026-09-09) - Request Changes\n\nFirst pass.\n\n"
                + "| ID | Disposition | Rationale |\n|---|---|---|\n| 401-W1 | Open | Raised |\n\n"
                + "## Not verified\n\n- Nothing.\n";
        var view = ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(db.dataSource(), ids, AnchorService.create(git, git, git))
                .mergeAndPersist(PR, view, job, Actor.reviewJob(job), EventOperation.MERGED);
    }

    private FindingKey w1() {
        return FindingKey.of(db.jdbc()
                .sql("SELECT key FROM finding WHERE file_id = '401-W1'")
                .query(String.class)
                .single());
    }

    private FindingEvent latest() {
        return FindingsModule.events(db.dataSource(), ids)
                .of(w1(), Optional.empty(), 10)
                .getFirst();
    }

    private RollbackPlan plan(String to) {
        return FindingsModule.rollbacks(db.dataSource(), git, ids, clock, ReopenProbe.accepting())
                .plan(w1(), to)
                .orElseThrow();
    }

    @Test
    void revertingAcrossAReReviewThatOnlyCarriedTheAnchorPlansNothing() {
        review(h1, "5", false);
        String created = latest().id();
        review(h2, "5", true);
        FindingEvent moved = latest();
        assertThat(moved.after().flatMap(s -> s.anchor())).hasValueSatisfying(a -> {
            assertThat(a.commit()).isEqualTo(h2);
            assertThat(a.lines()).isEqualTo(LineRange.of(8, 8));
        });

        RollbackPlan plan = plan(created);

        assertThat(plan.steps()).isEmpty();
    }

    @Test
    void revertingASeverityEditMadeBeforeTheReReviewOnlyUndoesIt() {
        review(h1, "5", false);
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock);
        String created = latest().id();
        EditOutcome edit = edits.changeSeverity(w1(), Severity.NIT, "joao");
        assertThat(edit).isInstanceOf(EditOutcome.Recorded.class);
        review(h2, "5", true);

        RollbackPlan plan = plan(created);

        assertThat(plan.steps())
                .containsExactly(new RollbackPlan.Step.Undo(
                        ((EditOutcome.Recorded) edit).edit().id(), EditKind.SEVERITY));
    }
}
