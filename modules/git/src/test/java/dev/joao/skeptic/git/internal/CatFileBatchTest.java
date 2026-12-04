package dev.joao.skeptic.git.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    @Test
    void multiLineRequestsAreRefused() {
        try (CatFileBatch batch = new CatFileBatch(ProcessRunners.jdk(), repo)) {
            // A newline would smuggle a second request and desynchronise the stream
            assertThatThrownBy(() -> batch.blob(rev("a.txt") + "\n" + rev("dir/b.txt")))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(batch.blob(rev("a.txt"))).isPresent();
        }
    }
}
