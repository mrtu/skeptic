package dev.joao.skeptic.git.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatFileBatchTest {
    @TempDir
    Path tempDir;

    private Path repo;
    private CommitSha head;

    @BeforeEach
    void buildRepo() throws Exception {
        repo = tempDir.resolve("repo");
        Map<String, CommitSha> shas = RepoBuilder.at(repo)
                .build(RepoSpec.builder()
                        .commit(
                                "c1",
                                List.of(),
                                Map.of(
                                        "a.txt", "alpha\n",
                                        "bin.dat", "x\0\n\0y\n\n",
                                        "dir/b.txt", "beta"))
                        .ref("master", "c1")
                        .build());
        head = shas.get("c1");
    }

    private String rev(String path) {
        return head.hex() + ":" + path;
    }

    @Test
    void reusesOneProcessForManyReads() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            assertThat(batch.blob(rev("a.txt")))
                    .hasValueSatisfying(b ->
                            assertThat(new String(b, StandardCharsets.UTF_8)).isEqualTo("alpha\n"));
            Optional<Long> pid = batch.pid();
            assertThat(pid).isPresent();
            for (int i = 0; i < 50; i++) {
                assertThat(batch.blob(rev("dir/b.txt"))).isPresent();
            }
            assertThat(batch.pid()).isEqualTo(pid);
        }
    }

    @Test
    void binaryContentWithNewlinesAndNulsIsExact() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            assertThat(batch.blob(rev("bin.dat"))).hasValue("x\0\n\0y\n\n".getBytes(StandardCharsets.UTF_8));
            // The stream stays in step after a binary body
            assertThat(batch.blob(rev("a.txt"))).hasValue("alpha\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void missingObjectsAndTreesAreEmptyAndKeepTheStreamInStep() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            assertThat(batch.blob(rev("nope.txt"))).isEmpty();
            assertThat(batch.blob(rev("dir"))).isEmpty();
            assertThat(batch.blob("f".repeat(40) + ":a.txt")).isEmpty();
            assertThat(batch.blob(rev("a.txt"))).isPresent();
        }
    }

    @Test
    void restartsAfterTheProcessDies() throws Exception {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            assertThat(batch.blob(rev("a.txt"))).isPresent();
            long first = batch.pid().orElseThrow();
            ProcessHandle h = ProcessHandle.of(first).orElseThrow();
            h.destroyForcibly();
            h.onExit().get();

            assertThat(batch.blob(rev("a.txt"))).hasValue("alpha\n".getBytes(StandardCharsets.UTF_8));
            assertThat(batch.pid()).isPresent().isNotEqualTo(Optional.of(first));
        }
    }

    @Test
    void closeStopsTheProcess() throws Exception {
        CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo);
        batch.blob(rev("a.txt"));
        long pid = batch.pid().orElseThrow();
        batch.close();
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isIn(Optional.empty(), Optional.of(false));
    }

    /**
     * The stderr drain blocks for the child's whole life. On a virtual thread it would pin a carrier, and a few dozen
     * idle readers stall every virtual thread of the JVM (wave M3 review, X-2). Only platform threads are listed by
     * {@link Thread#getAllStackTraces()}.
     */
    @Test
    void theStderrDrainRunsOnAPlatformThread() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            batch.blob(rev("a.txt"));
            assertThat(Thread.getAllStackTraces().keySet()).anySatisfy(thread -> {
                assertThat(thread.getName()).startsWith("cat-file-stderr-");
                assertThat(thread.isDaemon()).isTrue();
            });
        }
    }

    /**
     * Wave M3b review, N20-7: grep's stderr reader was the last pipe reader of git on a virtual thread, which a blocking
     * read can pin to its carrier (X-2).
     */
    @Test
    void grepsStderrIsReadOnAPlatformThread() throws InterruptedException {
        RealGitObjects.StderrHead head = RealGitObjects.StderrHead.start(new java.io.ByteArrayInputStream(
                "fatal: bad pattern".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        assertThat(head.text()).isEqualTo("fatal: bad pattern");
        assertThat(head.reader().isVirtual()).isFalse();
        assertThat(head.reader().isDaemon()).isTrue();
        assertThat(head.reader().getName()).startsWith("git-stderr-");
    }

    @Test
    void multiLineRequestsAreRefused() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            // A newline would smuggle a second request and desynchronise the stream
            assertThatThrownBy(() -> batch.blob(rev("a.txt") + "\n" + rev("dir/b.txt")))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(batch.blob(rev("a.txt"))).isPresent();
        }
    }

    /** Records every spec it is given, then runs it for real. */
    private static final class Recording implements ProcessRunner {
        final List<ProcessSpec> specs = new CopyOnWriteArrayList<>();
        private final ProcessRunner real = ProcessRunners.jdk();

        @Override
        public ProcessResult run(ProcessSpec spec) {
            specs.add(spec);
            return real.run(spec);
        }

        @Override
        public RunningProcess start(ProcessSpec spec) {
            specs.add(spec);
            return real.start(spec);
        }
    }

    @Test
    void sizesComeFromBatchCheckHeadersAlone() {
        Recording runner = new Recording();
        try (CatFileBatch sizes = CatFileBatch.check(runner, repo)) {
            assertThat(sizes.size(rev("a.txt"))).hasValue(6);
            assertThat(sizes.size(rev("bin.dat"))).hasValue(7);
            assertThat(sizes.size(rev("nope.txt"))).isEmpty();
            assertThat(sizes.size(rev("dir"))).isEmpty();
            // the stream stays in step: no body follows a --batch-check header
            assertThat(sizes.size(rev("dir/b.txt"))).hasValue(4);
            assertThat(sizes.pid()).isPresent();
        }
        assertThat(runner.specs)
                .singleElement()
                .extracting(ProcessSpec::command)
                .isEqualTo(List.of("git", "cat-file", "--batch-check"));
    }

    @Test
    void eachReaderAnswersOnlyItsOwnKind() {
        try (CatFileBatch sizes = CatFileBatch.check(ProcessRunners.jdk(), repo);
                CatFileBatch blobs = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            assertThatThrownBy(() -> sizes.blob(rev("a.txt"))).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> blobs.size(rev("a.txt"))).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void realObjectsLookUpSizesWithoutReadingBlobs() {
        Recording runner = new Recording();
        try (RealGitObjects objects = new RealGitObjects(runner, repo)) {
            assertThat(objects.blobSize(head, dev.joao.skeptic.core.model.RepoPath.of("dir/b.txt")))
                    .hasValue(4);
        }
        assertThat(runner.specs)
                .extracting(ProcessSpec::command)
                .containsExactly(List.of("git", "cat-file", "--batch-check"));
    }
}
