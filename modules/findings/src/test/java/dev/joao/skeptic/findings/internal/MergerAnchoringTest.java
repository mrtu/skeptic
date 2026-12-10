package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingMerger.MergedFinding;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.TestDatabase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The merger anchors findings only in the file with FIN-2's {@link AnchorService} (DESIGN §7.7 "In file only", §7.8
 * re-review), and the wave M2a review's N2-1 to N2-4 and R3-1.
 *
 * <p>The repository: {@code m0} the merge-base, {@code h1} changes line 5 of {@code src/A.java}, {@code h2} inserts
 * three lines at the top and edits what was line 15.
 */
class MergerAnchoringTest {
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

    private FindingMerger merger(AnchorService service) {
        return new FindingMergerImpl(
                db.jdbc(),
                new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),
                ids,
                Optional.of(service));
    }

    private FindingMerger merger() {
        return merger(AnchorService.create(git, git, git));
    }

    private List<MergedFinding> merge(FindingMerger merger, String file) {
        return merger.mergeAndPersist(PR, view(file), JobId.of(ids.next()));
    }

    private static ReviewFileView view(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
    }

    /** A file reviewed at {@code head}, with 401-W1 at {@code where} raised at {@code raisedAt}. */
    private String file(CommitSha head, String where, String raisedAt, String... newerRows) {
        StringBuilder log = new StringBuilder();
        if (newerRows.length > 0) {
            log.append("### 2026-03-05 - re-review @ `")
                    .append(head.hex(), 0, 10)
                    .append("` (skill 2026-09-09) - Request Changes\n\nSecond pass.\n\n")
                    .append("| ID | Disposition | Rationale |\n|---|---|---|\n");
            for (String row : newerRows) {
                log.append(row).append('\n');
            }
            log.append('\n');
        }
        return """
                # PR #401 Review - Anchors

                | Review metadata | |
                |---|---|
                | PR | #401 |
                | Reviewed at head | `%s` |
                | Base SHA | `%s` |
                | Skill version | 2026-09-09 |
                | Verdict | Request Changes |

                ## Findings

                #### Warnings (should fix)

                ##### 401-W1 - Something on A
                - **Where:** `%s`
                - **Raised:** 2026-03-01 · **Status:** Open
                - **What:** w
                - **Failure:** f
                - **Rule:** r

                ## Review log

                %s### 2026-03-01 - initial review @ `%s` (skill 2026-09-09) - Request Changes

                First pass.

                | ID | Disposition | Rationale |
                |---|---|---|
                | 401-W1 | Open | Raised |

                ## Not verified

                - Nothing.
                """.formatted(head.hex(), m0.hex(), where, log, raisedAt);
    }

    private FindingKey w1() {
        return FindingKey.of(db.jdbc()
                .sql("SELECT key FROM finding WHERE file_id = '401-W1'")
                .query(String.class)
                .single());
    }

    private record Row(String commit, int start, int end, boolean derived, String role, Optional<String> status) {}

    private List<Row> anchors() {
        return db.jdbc()
                .sql("""
                        SELECT commit_sha, line_start, line_end, derived, role, status FROM finding_anchor
                        WHERE finding_key = ? ORDER BY position
                        """)
                .param(w1().value())
                .query((rs, row) -> new Row(
                        rs.getString(1),
                        rs.getInt(2),
                        rs.getInt(3),
                        rs.getBoolean(4),
                        rs.getString(5),
                        Optional.ofNullable(rs.getString(6))))
                .list();
    }

    @Test
    void aFindingOnlyInTheFileGetsDerivedAnchorsFromItsWhere() {
        List<MergedFinding> merged = merge(merger(), file(h1, A + ":5", h1.hex().substring(0, 10)));

        assertThat(anchors()).containsExactly(new Row(h1.hex(), 5, 5, true, "PRIMARY", Optional.empty()));
        assertThat(merged.getFirst().anchors())
                .singleElement()
                .satisfies(a -> assertThat(a.quotedText()).isEqualTo("a5 changed"));
    }

    @Test
    void aReReviewCarriesTheStoredAnchorWhenTheWhereIsTheSame() {
        merge(merger(), file(h1, A + ":5", h1.hex().substring(0, 10)));

        merge(merger(), file(h2, A + ":5", h1.hex().substring(0, 10), "| 401-W1 | Open | Still there |"));

        assertThat(anchors()).containsExactly(new Row(h2.hex(), 8, 8, true, "PRIMARY", Optional.of("MOVED")));
        assertThat(FindingsModule.anchorStatuses(db.dataSource(), w1()))
                .containsExactly(Optional.of(AnchorStatus.MOVED));
    }

    @Test
    void aLostAnchorIsKeptAtItsOldCommitAndMarkedLost() {
        merge(merger(), file(h1, A + ":15", h1.hex().substring(0, 10)));

        merge(merger(), file(h2, A + ":15", h1.hex().substring(0, 10), "| 401-W1 | Open | Still there |"));

        assertThat(anchors()).containsExactly(new Row(h1.hex(), 15, 15, true, "PRIMARY", Optional.of("LOST")));
        assertThat(FindingsModule.anchorStatuses(db.dataSource(), w1()))
                .containsExactly(Optional.of(AnchorStatus.LOST));
    }

    @Test
    void aRewrittenWhereIsReadAgain() {
        merge(merger(), file(h1, A + ":5", h1.hex().substring(0, 10)));

        // The re-review moved the finding to the edited line 18 at h2 and said so in its own row
        merge(merger(), file(h2, A + ":18", h1.hex().substring(0, 10), "| 401-W1 | Regressed | Moved |"));

        assertThat(anchors()).containsExactly(new Row(h2.hex(), 18, 18, true, "PRIMARY", Optional.empty()));
    }

    @Test
    void anUnknownLogEntryHeadStoresNoGuessedAnchor() {
        merge(merger(), file(h2, A + ":5", "abcdef1234"));

        assertThat(anchors()).isEmpty();
    }

    @Test
    void aWhereTooLongToParseSafelyGivesNoAnchorsAndNoError() {
        String where = A + ":"
                + IntStream.rangeClosed(1, 4_000).mapToObj(Integer::toString).collect(Collectors.joining(","));

        merge(merger(), file(h1, where, h1.hex().substring(0, 10)));

        assertThat(anchors()).isEmpty();
    }

    @Test
    void aGitFailureLosesTheAnchorsInsteadOfFailingTheMerge() {
        merge(merger(), file(h1, A + ":5", h1.hex().substring(0, 10)));
        DiffSource failingDiffs = (base, head) -> {
            throw new InfrastructureException("diff over the cap");
        };
        LineMapper failingLines = (path, lines, from, to) -> {
            throw new InfrastructureException("diff over the cap");
        };

        merge(
                merger(AnchorService.create(git, failingDiffs, failingLines)),
                file(h2, A + ":5", h1.hex().substring(0, 10), "| 401-W1 | Open | Still there |"));

        assertThat(anchors()).containsExactly(new Row(h1.hex(), 5, 5, true, "PRIMARY", Optional.of("LOST")));
    }

    /** A file reviewed at {@code head} with {@code count} warnings, 401-W{n} at line {@code n} of {@code src/A.java}. */
    private String many(CommitSha head, int count, boolean rereview) {
        StringBuilder findings = new StringBuilder();
        StringBuilder raised = new StringBuilder();
        StringBuilder kept = new StringBuilder();
        for (int n = 1; n <= count; n++) {
            findings.append("##### 401-W")
                    .append(n)
                    .append(" - Something ")
                    .append(n)
                    .append("\n- **Where:** `")
                    .append(A)
                    .append(':')
                    .append(n)
                    .append("`\n- **Raised:** 2026-03-01 · **Status:** Open\n- **What:** w\n- **Failure:** f\n")
                    .append("- **Rule:** r\n\n");
            raised.append("| 401-W").append(n).append(" | Open | Raised |\n");
            kept.append("| 401-W").append(n).append(" | Open | Still there |\n");
        }
        String newer = rereview
                ? "### 2026-03-05 - re-review @ `" + head.hex().substring(0, 10)
                        + "` (skill 2026-09-09) - Request Changes\n\nSecond pass.\n\n"
                        + "| ID | Disposition | Rationale |\n|---|---|---|\n" + kept + "\n"
                : "";
        return "# PR #401 Review - Anchors\n\n| Review metadata | |\n|---|---|\n| PR | #401 |\n"
                + "| Reviewed at head | `" + head.hex() + "` |\n| Base SHA | `" + m0.hex() + "` |\n"
                + "| Skill version | 2026-09-09 |\n| Verdict | Request Changes |\n\n## Findings\n\n"
                + "#### Warnings (should fix)\n\n" + findings + "## Review log\n\n" + newer
                + "### 2026-03-01 - initial review @ `" + h1.hex().substring(0, 10)
                + "` (skill 2026-09-09) - Request Changes\n\nFirst pass.\n\n"
                + "| ID | Disposition | Rationale |\n|---|---|---|\n" + raised + "\n## Not verified\n\nNothing.\n";
    }

    /**
     * Wave UXb review, F24-4: the merger carried each finding's anchors in a call of its own, so a diff git could not
     * compute ran again for every finding under the PR lock. One call carries them all, and git is asked once.
     */
    @Test
    void aDiffGitCannotComputeIsTriedOnceForAllTheCarriedFindings() {
        merge(merger(), many(h1, 4, false));
        assertThat(statuses()).hasSize(4);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        LineMapper timingOut = (path, lines, from, to) -> {
            calls.incrementAndGet();
            throw new InfrastructureException("git diff timed out");
        };

        merge(merger(AnchorService.create(git, git, timingOut)), many(h2, 4, true));

        assertThat(calls).hasValue(1);
        assertThat(statuses())
                .hasSize(4)
                .allSatisfy(status -> assertThat(status).isEqualTo("LOST"));
    }

    /** Every anchor's status, of every finding. */
    private List<String> statuses() {
        return db.jdbc()
                .sql("SELECT COALESCE(status, '') FROM finding_anchor ORDER BY finding_key, position")
                .query(String.class)
                .list();
    }

    @Test
    void theCurrentSeverityIsTheOneTheNewestSeverityChangeRowGives() {
        List<MergedFinding> merged = merge(
                merger(),
                file(
                        h1,
                        A + ":5",
                        h1.hex().substring(0, 10),
                        "| 401-W1 | Open | Severity changed from Warning to Blocker: Changed by the reviewer |"));

        assertThat(merged.getFirst().severity()).isEqualTo(Severity.BLOCKER);
        assertThat(db.jdbc()
                        .sql("SELECT current_severity FROM finding WHERE file_id = '401-W1'")
                        .query(String.class)
                        .single())
                .isEqualTo("BLOCKER");
    }

    @Test
    void withoutAnAnchorServiceTheAnchorsAreLeftAlone() {
        new FindingMergerImpl(
                        db.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())), ids)
                .mergeAndPersist(PR, view(file(h1, A + ":5", h1.hex().substring(0, 10))), JobId.of(ids.next()));

        assertThat(anchors()).isEmpty();
    }
}
