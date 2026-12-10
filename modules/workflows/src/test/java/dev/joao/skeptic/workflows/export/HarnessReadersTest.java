package dev.joao.skeptic.workflows.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wave M3b review, N20-7: the harnesses closed their database only, so each left its {@code git cat-file} readers
 * running for the rest of the test JVM. Closing a harness closes its git readers too.
 */
public class HarnessReadersTest {
    @TempDir
    Path temp;

    @Test
    void anExportHarnessLeavesNoGitReaderBehind() throws Exception {
        Set<Long> before = catFiles();
        ExportHarness h = new ExportHarness(temp);
        h.git.blob(ExportHarness.HEAD, ExportHarness.BUILD_SH);
        h.diffs.diff(ExportHarness.MERGE_BASE, ExportHarness.HEAD);
        assertThat(started(before)).as("the harness reads through cat-file").isNotEmpty();

        h.close();

        assertNoneLeft(before);
    }

    /** The {@code git cat-file} processes this JVM started that still run. */
    public static Set<Long> catFiles() {
        return ProcessHandle.current()
                .descendants()
                .filter(ProcessHandle::isAlive)
                .filter(p -> p.info().commandLine().orElse("").contains("cat-file"))
                .map(ProcessHandle::pid)
                .collect(Collectors.toSet());
    }

    private static Set<Long> started(Set<Long> before) {
        Set<Long> now = catFiles();
        now.removeAll(before);
        return now;
    }

    /** Waits up to 10 s for every {@code git cat-file} started since {@code before} to end, and fails if one runs on. */
    public static void assertNoneLeft(Set<Long> before) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!started(before).isEmpty() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
        }
        assertThat(started(before)).as("cat-file readers left running").isEmpty();
    }
}
