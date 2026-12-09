package dev.joao.skeptic.workflows.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The index handler run in process over a small in-memory repository: stages, skips, endings and the directory. */
class IndexHandlerTest {
    private static final SymbolId WAVE = SymbolId.of("io.x.Hello#wave()");
    private static final SymbolId GREET = SymbolId.of("io.x.Hello#greet()");

    @TempDir
    Path temp;

    private IndexHarness h;

    private IndexHarness harness() {
        h = new IndexHarness(temp);
        return h;
    }

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    @Test
    void indexesTheJobsCommitRecordsItsStagesAndDeletesTheExport() throws Exception {
        IndexHarness h = harness();
        IndexHandler handler = h.handler(h.inProcess());
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();

        handler.handle(job, "{}", context);

        IndexReport report = h.store().report(head).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.files()).isEqualTo(1);
        // The facts answer for the head
        assertThat(h.facts().symbol(head, WAVE)).isPresent();
        assertThat(h.facts().symbol(head, GREET).orElseThrow().location().path().value())
                .isEqualTo("src/io/x/Hello.java");
        // Stages: the export's file count and the run's report
        assertThat(context.stages()).containsOnlyKeys(IndexHandler.EXPORT, IndexHandler.INDEX);
        assertThat(context.stages().get(IndexHandler.EXPORT)).contains("1");
        IndexReport staged =
                ReportJson.read(context.stages().get(IndexHandler.INDEX).orElseThrow());
        assertThat(staged.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(staged.commit()).isEqualTo(head);
        assertThat(h.events.types(job)).containsExactly("index-export", "index-started", "index-report");
        assertThat(summary(job, "index-report")).startsWith("READY: 1 files, 0 generated");
        // The export and the indexer's work directory are gone
        assertThat(h.jobDir(job)).doesNotExist();
        assertThat(h.runs).isEmptyDirectory();
    }

    @Test
    void aCommitAlreadyReadyIsSkippedWithoutAnExport() throws Exception {
        IndexHarness h = harness();
        IndexHandler handler = h.handler(h.inProcess());
        CommitSha head = h.sha("head");
        handler.handle(h.job(head.hex()), "{}", new IndexJobContext());
        IndexReport first = h.store().report(head).orElseThrow();
        h.clock.advance(Duration.ofHours(1));

        JobId again = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();
        handler.handle(again, "", context);

        assertThat(h.events.types(again)).containsExactly("index-skipped");
        assertThat(context.stages()).containsOnlyKeys(IndexHandler.INDEX);
        assertThat(h.store().report(head)).contains(first);
        assertThat(h.jobDir(again)).doesNotExist();
    }

    @Test
    void aReindexReplacesTheReadyRunOnceTheNewOneIsReady() throws Exception {
        IndexHarness h = harness();
        IndexHandler handler = h.handler(h.inProcess());
        CommitSha head = h.sha("head");
        handler.handle(h.job(head.hex()), "{}", new IndexJobContext());
        h.clock.advance(Duration.ofHours(1));

        JobId again = h.job(head.hex());
        handler.handle(again, "{\"reindex\": true}", new IndexJobContext());

        IndexReport report = h.store().report(head).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.startedAt()).isEqualTo(TestIndexMains.NOW.plus(Duration.ofHours(1)));
        assertThat(h.store().commits()).containsExactly(head);
        assertThat(h.events.types(again)).contains("index-export", "index-report");
    }

    @Test
    void aJobWhoseIndexStageCompletedBeforeARestartIsNotIndexedAgain() throws Exception {
        IndexHarness h = harness();
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();
        context.completeStage(IndexHandler.EXPORT, Optional.of("1"));
        context.completeStage(IndexHandler.INDEX, Optional.of("{}"));
        // What an earlier attempt left in the directory goes too
        Files.createDirectories(h.jobDir(job).resolve("src"));

        h.handler(h.inProcess()).handle(job, "{}", context);

        assertThat(h.store().report(head)).isEmpty();
        assertThat(h.events.types(job)).containsExactly("index-skipped");
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aJobWhoseExportCompletedBeforeARestartExportsAgain() throws Exception {
        IndexHarness h = harness();
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();
        context.completeStage(IndexHandler.EXPORT, Optional.of("1"));
        // The directory went with the attempt, or holds a partial export
        Files.createDirectories(h.jobDir(job).resolve("src/io/x"));
        Files.writeString(h.jobDir(job).resolve("src/io/x/Stale.java"), "package io.x; class Stale {}");

        h.handler(h.inProcess()).handle(job, "{}", context);

        assertThat(h.store().report(head).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(h.facts().symbol(head, SymbolId.of("io.x.Stale"))).isEmpty();
        assertThat(h.facts().symbol(head, WAVE)).isPresent();
    }

    @Test
    void aCommitWithoutJavaFailsTheExportAndLeavesNothing() {
        IndexHarness h = harness();
        CommitSha docs = h.sha("docs");
        JobId job = h.job(docs.hex());
        IndexJobContext context = new IndexJobContext();

        assertThatThrownBy(() -> h.handler(h.inProcess()).handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith("EXPORT_FAILED: No .java files listed");
                });

        assertThat(context.stages()).isEmpty();
        assertThat(h.store().report(docs)).isEmpty();
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aCancelBeforeTheExportEndsWithoutIndexing() throws Exception {
        IndexHarness h = harness();
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();
        context.cancel();

        h.handler(h.inProcess()).handle(job, "{}", context);

        assertThat(h.events.types(job)).containsExactly("index-cancelled");
        assertThat(context.stages()).isEmpty();
        assertThat(h.store().report(head)).isEmpty();
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "{\"reindex\": \"yes\"}", "{\"force\": true}", "not json", "1"})
    void paramsOtherThanReindexFail(String params) {
        IndexHarness h = harness();
        JobId job = h.job(h.sha("head").hex());

        assertThatThrownBy(() -> h.handler(h.inProcess()).handle(job, params, new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason()).startsWith("INVALID_PARAMS: "));
        assertThat(h.store().commits()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc1234", "ABCDEF0123456789ABCDEF0123456789ABCDEF01"})
    void aJobWithoutAFullCommitFails(String head) {
        IndexHarness h = harness();
        JobId job = h.job(head);

        assertThatThrownBy(() -> h.handler(h.inProcess()).handle(job, "{}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason()).startsWith("INVALID_COMMIT: "));
    }

    @Test
    void anUnknownJobFails() {
        IndexHarness h = harness();

        assertThatThrownBy(() -> h.handler(h.inProcess())
                        .handle(JobId.of("01JDXNDEX00000000000000099"), "{}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason()).startsWith("JOB_NOT_FOUND: "));
    }

    @Test
    void runsLeftIndexingByAStoppedProcessAreMarkedFailedAtStartUp() {
        IndexHarness h = harness();
        CommitSha head = h.sha("head");
        h.store().begin(head, TestIndexMains.NOW);

        assertThat(h.handler(h.inProcess()).failInterrupted()).isEqualTo(1);

        IndexReport report = h.store().report(head).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).contains("interrupted");
    }

    @Test
    void anAbandonedJobLosesTheDirectoryAnEarlierAttemptLeft() throws Exception {
        IndexHarness h = harness();
        JobId job = h.job(h.sha("head").hex());
        Files.createDirectories(h.jobDir(job).resolve("src/io/x"));

        h.handler(h.inProcess()).abandoned(job);

        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void theHandlerIsDeterministicWithTwoStages() {
        IndexHarness h = harness();
        IndexHandler handler = h.handler(h.inProcess());

        assertThat(handler.isDeterministic()).isTrue();
        assertThat(handler.stages()).containsExactly(IndexHandler.EXPORT, IndexHandler.INDEX);
    }

    private String summary(JobId job, String type) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals(type))
                .map(JobEvent::summary)
                .findFirst()
                .orElseThrow();
    }
}
