package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every change the user's edits, an export and a review's merge make to a finding is in its history, attributed, with
 * the state before and after (THR-1, finding-threads §4). On PR 301 of {@link ExportFixture}.
 */
class ExportHistoryTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private final DocumentedRulesLint rules = new DocumentedRulesLint();

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    private List<FindingEvent> events(FindingKey key) {
        return FindingsModule.events(f.db.dataSource(), f.ids).of(key, Optional.empty(), 100);
    }

    private FindingEvent latest(FindingKey key) {
        return events(key).getFirst();
    }

    private ExportResult export(JobId job) {
        return f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, job), Actor.exportJob(job));
    }

    @Test
    void aHumanAddIsCreatedByTheUserAndItsExportAssignsTheId() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");

        FindingEvent created = latest(add.finding());
        assertThat(created.operation()).isEqualTo(EventOperation.CREATED);
        assertThat(created.actor()).isEqualTo(Actor.user("joao"));
        assertThat(created.before()).isEmpty();
        assertThat(created.after()).hasValueSatisfying(s -> {
            assertThat(s.status()).isEqualTo(FindingStatus.DRAFT);
            assertThat(s.origin()).isEqualTo(FindingOrigin.HUMAN);
            assertThat(s.fileId()).isEmpty();
            assertThat(s.title()).isEqualTo("Loader reads twice");
            assertThat(s.anchor())
                    .hasValueSatisfying(a -> assertThat(a.lines().start()).isEqualTo(5));
        });
        assertThat(created.refs().edit()).contains(add.id());

        JobId job = f.job();
        assertThat(export(job)).isInstanceOf(ExportResult.Exported.class);

        FindingEvent assigned = latest(add.finding());
        assertThat(assigned.operation()).isEqualTo(EventOperation.ID_ASSIGNED);
        assertThat(assigned.actor()).isEqualTo(Actor.exportJob(job));
        assertThat(assigned.refs().job()).contains(job);
        assertThat(assigned.before().flatMap(FindingSnapshot::fileId)).isEmpty();
        assertThat(assigned.after()).hasValueSatisfying(s -> {
            assertThat(s.fileId().map(FindingFileId::toString)).contains("301-W4");
            assertThat(s.status()).isEqualTo(FindingStatus.OPEN);
        });
        assertThat(assigned.seq()).isEqualTo(created.seq() + 1);
    }

    @Test
    void aVoidIsTheUsersEditAndItsExportClosesTheFinding() {
        f = new ExportFixture(dir);
        FindingKey s1 = f.key("301-S1");
        PendingEdit voided = recorded(f.edits.voidFinding(s1, "Strings are fine here", "joao"));

        FindingEvent made = latest(s1);
        assertThat(made.operation()).isEqualTo(EventOperation.EDIT_MADE);
        assertThat(made.actor()).isEqualTo(Actor.user("joao"));
        assertThat(made.reason()).contains("Strings are fine here");
        assertThat(made.refs().edit()).contains(voided.id());
        // The store is as it was: only the edits pending changed (THR-2 keeps them in the snapshot)
        assertThat(made.before().orElseThrow().pendingEdits()).contains(java.util.List.of());
        assertThat(made.after().orElseThrow().pendingEdits()).contains(java.util.List.of(voided.id()));
        assertThat(made.before().map(b -> b.status())).isEqualTo(made.after().map(a -> a.status()));

        JobId job = f.job();
        export(job);

        FindingEvent exported = latest(s1);
        assertThat(exported.operation()).isEqualTo(EventOperation.EXPORTED);
        assertThat(exported.actor()).isEqualTo(Actor.exportJob(job));
        assertThat(exported.before().map(FindingSnapshot::status)).contains(FindingStatus.OPEN);
        assertThat(exported.after().map(FindingSnapshot::status)).contains(FindingStatus.VOIDED);
    }

    @Test
    void anExportWithNoActorIsSkeptics() {
        f = new ExportFixture(dir);
        FindingKey s1 = f.key("301-S1");
        recorded(f.edits.voidFinding(s1, "Strings are fine here", "joao"));
        JobId job = f.job();

        f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, job));

        assertThat(latest(s1).actor()).isEqualTo(Actor.system());
        assertThat(latest(s1).refs().job()).contains(job);
    }

    @Test
    void anEditOfAFindingAReReviewFixedLapsesInTheExport() throws IOException {
        f = new ExportFixture(dir);
        FindingKey w2 = f.key("301-W2");
        PendingEdit voided = recorded(f.edits.voidFinding(w2, "Not a problem", "joao"));
        Files.writeString(f.reviewFile, MergeStatusTest.w2Fixed(f.fixtureText()));
        JobId job = f.job();

        export(job);

        FindingEvent lapsed = latest(w2);
        assertThat(lapsed.operation()).isEqualTo(EventOperation.LAPSED);
        assertThat(lapsed.actor()).isEqualTo(Actor.exportJob(job));
        assertThat(lapsed.refs().edit()).contains(voided.id());
        assertThat(lapsed.reason()).hasValueSatisfying(r -> assertThat(r).contains("301-W2"));
    }

    @Test
    void anUndoIsRecordedAndAnUndoneAddLeavesTheFindingGone() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        PendingEdit severity = recorded(f.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));

        recorded(f.edits.undo(severity.id(), "maria"));

        FindingEvent undone = latest(w1);
        assertThat(undone.operation()).isEqualTo(EventOperation.EDIT_UNDONE);
        assertThat(undone.actor()).isEqualTo(Actor.user("maria"));
        assertThat(undone.refs().edit()).contains(severity.id());

        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        recorded(f.edits.undo(add.id(), "joao"));

        FindingEvent gone = latest(add.finding());
        assertThat(gone.operation()).isEqualTo(EventOperation.EDIT_UNDONE);
        assertThat(gone.before()).isPresent();
        assertThat(gone.after()).isEmpty();
    }

    @Test
    void aSecondEditOfAKindReplacesTheFirst() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        recorded(f.edits.editText(
                w1,
                new EditPayload.Text(
                        Optional.of("First title"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()),
                "joao"));
        assertThat(latest(w1).operation()).isEqualTo(EventOperation.EDIT_MADE);

        PendingEdit second = recorded(f.edits.editText(
                w1,
                new EditPayload.Text(
                        Optional.of("Second title"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()),
                "joao"));

        FindingEvent replaced = latest(w1);
        assertThat(replaced.operation()).isEqualTo(EventOperation.EDIT_REPLACED);
        assertThat(replaced.refs().edit()).contains(second.id());
    }

    @Test
    void aRefusedEditLeavesNoEvent() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        int before = events(w1).size();

        f.edits.changeSeverity(w1, Severity.WARNING, "joao");

        assertThat(events(w1)).hasSize(before);
    }

    @Test
    void aReviewMergeThatChangesTitleAndSeverityIsMergedByTheReview() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        String text = f.fixtureText()
                .replace("##### 301-W1 - Cache is never invalidated", "##### 301-W1 - Cache is never cleared")
                .replace(
                        "| 301-W1 | Open | Still no invalidation in `SettingsCache.java:20-28` |",
                        "| 301-W1 | Open | Severity changed from Warning to Blocker: stale settings are a bug |");
        JobId job = f.job();

        FindingsModule.merger(f.db.dataSource(), f.ids)
                .mergeAndPersist(PR, view(text), job, Actor.reviewJob(job), EventOperation.MERGED);

        FindingEvent merged = latest(w1);
        assertThat(merged.operation()).isEqualTo(EventOperation.MERGED);
        assertThat(merged.actor()).isEqualTo(Actor.reviewJob(job));
        assertThat(merged.refs().job()).contains(job);
        assertThat(merged.refs().logEntry())
                .hasValueSatisfying(e -> assertThat(e).contains("re-review"));
        assertThat(merged.head().map(h -> h.hex())).contains("3333333333333333333333333333333333333333");
        assertThat(merged.before()).hasValueSatisfying(s -> {
            assertThat(s.title()).isEqualTo("Cache is never invalidated");
            assertThat(s.severity()).isEqualTo(Severity.WARNING);
        });
        assertThat(merged.after()).hasValueSatisfying(s -> {
            assertThat(s.title()).isEqualTo("Cache is never cleared");
            assertThat(s.severity()).isEqualTo(Severity.BLOCKER);
        });
        assertThat(merged.revertible()).isTrue();
        // Findings the merge left as they were have no new event
        assertThat(events(f.key("301-S1"))).hasSize(1);
    }

    @Test
    void aMergeThatClosesAFindingRecordsTheDisposition() {
        f = new ExportFixture(dir);
        FindingKey w2 = f.key("301-W2");
        JobId job = f.job();

        FindingsModule.merger(f.db.dataSource(), f.ids)
                .mergeAndPersist(
                        PR,
                        view(MergeStatusTest.w2Fixed(f.fixtureText())),
                        job,
                        Actor.reviewJob(job),
                        EventOperation.MERGED);

        FindingEvent closed = latest(w2);
        assertThat(closed.operation()).isEqualTo(EventOperation.MERGED);
        assertThat(closed.actor()).isEqualTo(Actor.reviewJob(job));
        assertThat(closed.before().map(FindingSnapshot::status)).contains(FindingStatus.OPEN);
        assertThat(closed.after().map(FindingSnapshot::status)).contains(FindingStatus.FIXED);
        assertThat(closed.reason()).hasValueSatisfying(r -> assertThat(r).contains("FIXED"));
    }

    @Test
    void theAgentsDispositionReplacingTheReviewersRowIsTheReviews() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        FindingFileId id = FindingFileId.parse("301-W1").orElseThrow();
        recorded(f.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        JobId review = f.job();
        // The review exported the reviewer's severity change before it ran: an Open row of the review's job
        export(review);
        int before = events(w1).size();
        var sink = FindingsModule.store(f.db.dataSource(), f.git, f.git, f.ids).submissions();

        sink.submitDisposition(
                new ReviewScope(review, PR, f.head(), f.head(), Set.of(id)),
                new DispositionSubmission(id, Disposition.OPEN, "Still no invalidation"));

        assertThat(events(w1)).hasSize(before + 1);
        FindingEvent replaced = latest(w1);
        assertThat(replaced.operation()).isEqualTo(EventOperation.MERGED);
        assertThat(replaced.actor()).isEqualTo(Actor.reviewJob(review));
        assertThat(replaced.reason()).hasValueSatisfying(r -> assertThat(r).contains("human pass"));
    }

    @Test
    void anUnmergedDispositionIsTheFindingsOnlyOnceItsReviewMerges() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        FindingFileId id = FindingFileId.parse("301-W1").orElseThrow();
        int before = events(w1).size();
        JobId review = f.job();
        var sink = FindingsModule.store(f.db.dataSource(), f.git, f.git, f.ids).submissions();

        sink.submitDisposition(
                new ReviewScope(review, PR, f.head(), f.head(), Set.of(id)),
                new DispositionSubmission(id, Disposition.OPEN, "Still no invalidation"));

        assertThat(events(w1)).hasSize(before);

        FindingsModule.merger(f.db.dataSource(), f.ids)
                .mergeAndPersist(PR, view(f.fixtureText()), review, Actor.reviewJob(review), EventOperation.MERGED);

        assertThat(events(w1)).hasSize(before + 1);
        FindingEvent merged = latest(w1);
        assertThat(merged.operation()).isEqualTo(EventOperation.MERGED);
        assertThat(merged.revertible()).as("the finding's state did not change").isFalse();
    }

    @Test
    void anExporterOrMergerThatKeepsNoHistoryIgnoresTheActor() {
        f = new ExportFixture(dir);
        java.util.List<String> calls = new java.util.ArrayList<>();
        Exporter plain = new Exporter() {
            @Override
            public ExportResult export(ExportRequest request) {
                calls.add("export");
                return new ExportResult.NothingPending(0);
            }

            @Override
            public Optional<ExportResult.Exported> recover(ExportRequest request) {
                calls.add("recover");
                return Optional.empty();
            }

            @Override
            public Optional<ExportResult> refusal(dev.joao.skeptic.core.model.PrNumber pr, Path reviewFile) {
                return Optional.empty();
            }
        };
        JobId job = f.job();
        ExportRequest request = ExportRequest.humanPass(PR, f.reviewFile, job);

        assertThat(plain.export(request, Actor.exportJob(job))).isEqualTo(new ExportResult.NothingPending(0));
        assertThat(plain.recover(request, Actor.exportJob(job))).isEmpty();
        dev.joao.skeptic.findings.FindingMerger merger = (pr, file, j) -> {
            calls.add("merge");
            return List.of();
        };
        assertThat(merger.mergeAndPersist(PR, view(f.fixtureText()), job, Actor.system(), EventOperation.MERGED))
                .isEmpty();

        assertThat(calls).containsExactly("export", "recover", "merge");
    }

    @Test
    void theFixturesOwnMergeIsSkeptics() {
        f = new ExportFixture(dir);

        assertThat(events(f.key("301-W1"))).singleElement().satisfies(e -> {
            assertThat(e.operation()).isEqualTo(EventOperation.CREATED);
            assertThat(e.actor()).isEqualTo(Actor.system());
            assertThat(e.before()).isEmpty();
        });
    }

    /** Promotes, then fails as a process killed before the commit would. */
    private static final class DiesAfterPromoting implements Promoter {
        @Override
        public PromotionResult promote(byte[] staged, Path target, Optional<byte[]> previousBytes) {
            FindingsModule.promoter().promote(staged, target, previousBytes);
            throw new IllegalStateException("killed after the rename");
        }
    }

    @Test
    void aRecoveredExportIsRecordedOnceWhenItCompletes() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first), Actor.exportJob(first)))
                .hasMessageContaining("killed");
        assertThat(latest(add.finding()).operation())
                .as("the killed export's events rolled back with its store")
                .isEqualTo(EventOperation.CREATED);
        JobId second = f.job();

        Optional<ExportResult.Exported> recovered =
                f.exporter(rules).recover(ExportRequest.humanPass(PR, f.reviewFile, second), Actor.exportJob(second));

        assertThat(recovered).isPresent();
        FindingEvent completed = latest(add.finding());
        assertThat(completed.operation()).isEqualTo(EventOperation.ID_ASSIGNED);
        assertThat(completed.actor()).isEqualTo(Actor.exportJob(second));
        assertThat(completed.refs().job()).contains(first);
        assertThat(completed.reason()).hasValueSatisfying(r -> assertThat(r).contains("completed export " + first));
        assertThat(completed.after().flatMap(FindingSnapshot::fileId).map(FindingFileId::toString))
                .contains("301-W4");
    }

    private static dev.joao.skeptic.reviewfile.ReviewFileView view(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
    }
}
