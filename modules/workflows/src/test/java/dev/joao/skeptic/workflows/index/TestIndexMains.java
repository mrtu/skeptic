package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Child JVM mains for the index tests: the real launcher, and children that fail in each way a child can. */
public final class TestIndexMains {
    static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private TestIndexMains() {}

    /** The app's main with a fixed clock. */
    public static final class Real {
        public static void main(String[] args) {
            System.exit(IndexLauncher.run(
                    args,
                    Clock.fixed(NOW, ZoneOffset.UTC),
                    ProcessRunners.jdk(),
                    System.in,
                    () -> Runtime.getRuntime().halt(IndexLauncher.PARENT_GONE),
                    System.err));
        }
    }

    /** Reports a failed run without touching {@code index.db}. */
    public static final class FailedReport {
        public static void main(String[] args) throws IOException {
            IndexReport report = new IndexReport(
                    CommitSha.of(arg(args, "--commit")),
                    IndexStatus.State.FAILED,
                    0,
                    0,
                    0,
                    0,
                    Map.of(),
                    List.of(),
                    0,
                    Optional.of("synthetic failure"),
                    NOW,
                    Optional.of(NOW),
                    Optional.empty(),
                    OptionalLong.empty());
            Files.writeString(Path.of(arg(args, "--report")), ReportJson.write(report));
        }
    }

    /** Exits 1 with a message and no report. */
    public static final class Crash {
        public static void main(String[] args) {
            System.out.println("the index starts and reads its arguments");
            System.err.println("boom: the index could not start");
            System.exit(1);
        }
    }

    /** Prints a mebibyte more than the log keeps, then exits 1 with no report. */
    public static final class Chatty {
        public static void main(String[] args) {
            byte[] line = ("x".repeat(1023) + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for (long written = 0; written < IndexSettings.LOG_BYTES + 1024 * 1024; written += line.length) {
                System.out.write(line, 0, line.length);
            }
            System.out.flush();
            System.exit(1);
        }
    }

    /** Begins a run, then runs out of heap. */
    public static final class OutOfMemory {
        public static void main(String[] args) {
            begin(args);
            List<long[]> hoard = new ArrayList<>();
            while (true) {
                hoard.add(new long[1 << 20]);
            }
        }
    }

    /** Begins a run, writes its pid to {@code <report>.started} and waits forever. */
    public static final class Hanging {
        public static void main(String[] args) throws Exception {
            begin(args);
            Path started = Path.of(arg(args, "--report") + ".started");
            Files.writeString(started, Long.toString(ProcessHandle.current().pid()));
            Thread.currentThread().join();
        }
    }

    private static void begin(String[] args) {
        DriverManagerDataSource db = new DriverManagerDataSource(SqliteDataSources.url(Path.of(arg(args, "--db"))));
        new IndexStore(db).begin(CommitSha.of(arg(args, "--commit")), NOW);
    }

    private static String arg(String[] args, String flag) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(flag)) {
                return args[i + 1];
            }
        }
        throw new IllegalArgumentException("no " + flag);
    }
}
