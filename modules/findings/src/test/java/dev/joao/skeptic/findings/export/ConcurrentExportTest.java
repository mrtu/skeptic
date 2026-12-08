package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Ids are allocated at write time under the PR lock, so two exports of one PR that overlap give their new findings
 * different ids and both succeed. Latches, not sleeps: the first export holds the lock in its lint until the second
 * has asked for it.
 */
class ConcurrentExportTest {
    private static final String SECOND = "second-export";

    @TempDir
    Path dir;

    @Test
    void overlappingExportsGiveNewFindingsDifferentIdsAndBothSucceed() throws Exception {
        CountDownLatch firstIsLinting = new CountDownLatch(1);
        CountDownLatch secondAskedForTheLock = new CountDownLatch(1);
        AtomicBoolean firstLint = new AtomicBoolean(true);
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint holdsTheFirst = (file, pr, skill, previous) -> {
            if (previous.isPresent() && firstLint.getAndSet(false)) {
                firstIsLinting.countDown();
                await(secondAskedForTheLock);
            }
            return rules.lint(file, pr, skill, previous);
        };
        PrLocks watched = new PrLocks() {
            @Override
            public Held lock(PrNumber pr) {
                if (Thread.currentThread().getName().equals(SECOND)) {
                    secondAskedForTheLock.countDown();
                }
                return super.lock(pr);
            }
        };

        try (ExportFixture f = new ExportFixture(dir)) {
            Exporter exporter = f.exporter(holdsTheFirst, watched);
            PendingEdit x = f.add(Severity.WARNING, "First");
            ExecutorService first = Executors.newSingleThreadExecutor();
            ExecutorService second = Executors.newSingleThreadExecutor(r -> new Thread(r, SECOND));
            try {
                CompletableFuture<ExportResult> a = CompletableFuture.supplyAsync(
                        () -> exporter.export(ExportRequest.humanPass(PR, f.reviewFile, f.job())), first);
                await(firstIsLinting);
                PendingEdit y = f.add(Severity.WARNING, "Second");
                CompletableFuture<ExportResult> b = CompletableFuture.supplyAsync(
                        () -> exporter.export(ExportRequest.humanPass(PR, f.reviewFile, f.job())), second);

                ExportResult ra = a.get(30, TimeUnit.SECONDS);
                ExportResult rb = b.get(30, TimeUnit.SECONDS);

                assertThat(ra).isInstanceOf(ExportResult.Exported.class);
                assertThat(rb).isInstanceOf(ExportResult.Exported.class);
                assertThat(((ExportResult.Exported) ra).newIds())
                        .containsExactlyEntriesOf(java.util.Map.of(
                                x.finding(), FindingFileId.parse("301-W4").orElseThrow()));
                assertThat(((ExportResult.Exported) rb).newIds())
                        .containsExactlyEntriesOf(java.util.Map.of(
                                y.finding(), FindingFileId.parse("301-W5").orElseThrow()));
                String text = f.fileText();
                assertThat(text).contains("##### 301-W4 - First", "##### 301-W5 - Second");
                assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
            } finally {
                first.shutdownNow();
                second.shutdownNow();
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).as("latch released").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
