package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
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
 * A re-review's merge that carries an anchor which moved, or loses one, records {@code REANCHORED} with the anchor
 * before and after (finding-threads §4.2). The repository is {@link MergerAnchoringTest}'s.
 */
class AnchorHistoryTest {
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
        String a2 = "top1\ntop2\ntop3\n" + a1.replace("a15\n", "a15 edited\n");
        return RepoSpec.builder()
                .commit("m0", List.of(), Map.of(A, a0))
                .change("h1", "m0", Map.of(A, a1))
                .change("h2", "h1", Map.of(A, a2))
                .build();
    }

    private JobId review(CommitSha head, String line, boolean rereview) {
        return merge(head, line, rereview, Actor::reviewJob, EventOperation.MERGED);
    }

    private JobId merge(
            CommitSha head,
            String line,
            boolean rereview,
            java.util.function.Function<JobId, Actor> actor,
            EventOperation operation) {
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
                .mergeAndPersist(PR, view, job, actor.apply(job), operation);
        return job;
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

    @Test
    void aFindingOnlyInTheFileIsCreatedByTheMergeWithItsDerivedAnchor() {
        JobId job = review(h1, "5", false);

        FindingEvent created = latest();
        assertThat(created.operation()).isEqualTo(EventOperation.CREATED);
        assertThat(created.actor()).isEqualTo(Actor.reviewJob(job));
        assertThat(created.head()).contains(h1);
        assertThat(created.after().flatMap(s -> s.anchor()))
                .hasValueSatisfying(a -> assertThat(a.lines()).isEqualTo(LineRange.line(5)));
    }

    @Test
    void aCarriedAnchorThatMovedIsReanchored() {
        review(h1, "5", false);
        JobId rereview = review(h2, "5", true);

        FindingEvent moved = latest();
        assertThat(moved.operation()).isEqualTo(EventOperation.REANCHORED);
        assertThat(moved.actor()).isEqualTo(Actor.reviewJob(rereview));
        assertThat(moved.before().flatMap(s -> s.anchor())).hasValueSatisfying(a -> {
            assertThat(a.commit()).isEqualTo(h1);
            assertThat(a.lines()).isEqualTo(LineRange.line(5));
            assertThat(a.state()).isEmpty();
        });
        assertThat(moved.after().flatMap(s -> s.anchor())).hasValueSatisfying(a -> {
            assertThat(a.commit()).isEqualTo(h2);
            assertThat(a.lines()).isEqualTo(LineRange.line(8));
            assertThat(a.state()).contains(AnchorStatus.MOVED);
        });
    }

    @Test
    void aCarryForwardThatMovesTheAnchorIsReanchoredByTheCarry() {
        review(h1, "5", false);
        JobId carry = merge(h2, "5", true, Actor::carryJob, EventOperation.CARRIED_FORWARD);

        FindingEvent moved = latest();
        assertThat(moved.operation()).isEqualTo(EventOperation.REANCHORED);
        assertThat(moved.actor()).isEqualTo(Actor.carryJob(carry));
    }

    @Test
    void aCarriedAnchorThatWasLostIsReanchoredAndKeptAtItsOldCommit() {
        review(h1, "15", false);
        review(h2, "15", true);

        FindingEvent lost = latest();
        assertThat(lost.operation()).isEqualTo(EventOperation.REANCHORED);
        assertThat(lost.after().flatMap(s -> s.anchor())).hasValueSatisfying(a -> {
            assertThat(a.commit()).isEqualTo(h1);
            assertThat(a.lines()).isEqualTo(LineRange.line(15));
            assertThat(a.state()).contains(AnchorStatus.LOST);
        });
    }
}
