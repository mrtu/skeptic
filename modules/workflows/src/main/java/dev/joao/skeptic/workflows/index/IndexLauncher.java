package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.index.ImmutablesProcessor;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.JavaIndexer;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The child JVM's side of an index run ({@link IndexSettings.ChildJvm}): indexes one exported commit into
 * {@code index.db} with {@link JavaIndexer} and writes the run's report as JSON for the parent. The {@code main} lives
 * in {@code app}, which owns the system clock.
 *
 * <p>Arguments: {@code --commit <sha> --source <dir> --work <dir> --db <index.db> --report <file> --javac <path>
 * --release <level> --generation-timeout-ms <n>}, and optionally {@code --bazel-cache <dir>} and
 * {@code --immutables <coordinate>:<version>:<sha256>}.
 *
 * <p>The parent keeps the child's stdin open and never writes to it. When it closes, the parent has died, and the
 * child stops at once ({@code onParentGone}), so an orphan never writes into {@code index.db} after the next start
 * marked its run failed.
 */
public final class IndexLauncher {
    /** The report was written: the run is {@code READY} or {@code FAILED}, as the report says. */
    public static final int OK = 0;
    /** Something outside the run failed, such as opening {@code index.db}. The run may be left indexing. */
    public static final int ERROR = 1;
    /** The arguments were wrong. Nothing ran. */
    public static final int USAGE = 2;
    /** The exit status a main uses when the parent died. */
    public static final int PARENT_GONE = 70;

    private static final Set<String> REQUIRED =
            Set.of("commit", "source", "work", "db", "report", "javac", "release", "generation-timeout-ms");
    private static final Set<String> OPTIONAL = Set.of("bazel-cache", "immutables");

    private IndexLauncher() {}

    /** What the arguments ask for. */
    record Request(CommitSha commit, Path source, Path db, Path report, IndexerConfig config) {}

    /**
     * Runs one index.
     *
     * @param parent the stream whose end means the parent died, normally {@code System.in}
     * @param onParentGone what to do then, normally halting the JVM
     * @return {@link #OK}, {@link #ERROR} or {@link #USAGE}
     */
    public static int run(
            String[] args,
            Clock clock,
            ProcessRunner processes,
            InputStream parent,
            Runnable onParentGone,
            PrintStream err) {
        Request request;
        try {
            request = parse(List.of(args));
        } catch (IllegalArgumentException e) {
            err.println("index: " + e.getMessage());
            return USAGE;
        }
        watchParent(parent, onParentGone);
        try {
            Files.createDirectories(request.db().toAbsolutePath().getParent());
            // A connection per use: the app's one-connection pool needs Hikari, which only app has
            DriverManagerDataSource db = new DriverManagerDataSource(SqliteDataSources.url(request.db()));
            // The app migrated it at start-up: this only checks, unless the child runs alone
            SchemaMigrator.migrate(db, List.of(IndexModule.SCHEMA));
            IndexReport report =
                    new JavaIndexer(db, processes, clock, request.config()).index(request.commit(), request.source());
            Path partial = request.report().resolveSibling(request.report().getFileName() + ".partial");
            Files.writeString(partial, ReportJson.write(report), StandardCharsets.UTF_8);
            Files.move(partial, request.report(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return OK;
        } catch (IOException | RuntimeException e) {
            err.println("index: " + e);
            return ERROR;
        }
    }

    static Request parse(List<String> args) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i < args.size(); i += 2) {
            String flag = args.get(i);
            if (!flag.startsWith("--")) {
                throw new IllegalArgumentException("expected a --flag, got " + flag);
            }
            String name = flag.substring(2);
            if (!REQUIRED.contains(name) && !OPTIONAL.contains(name)) {
                throw new IllegalArgumentException("unknown flag " + flag);
            }
            if (i + 1 >= args.size()) {
                throw new IllegalArgumentException(flag + " needs a value");
            }
            if (values.put(name, args.get(i + 1)) != null) {
                throw new IllegalArgumentException(flag + " given twice");
            }
        }
        List<String> missing = new ArrayList<>();
        REQUIRED.stream().sorted().filter(r -> !values.containsKey(r)).forEach(r -> missing.add("--" + r));
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("missing " + String.join(", ", missing));
        }
        long timeoutMs;
        try {
            timeoutMs = Long.parseLong(values.get("generation-timeout-ms"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--generation-timeout-ms must be a number", e);
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("--generation-timeout-ms must be positive");
        }
        IndexerConfig config = new IndexerConfig(
                Path.of(required(values, "work")),
                Optional.ofNullable(values.get("bazel-cache")).map(Path::of),
                Optional.ofNullable(values.get("immutables")).map(IndexLauncher::immutables),
                Path.of(required(values, "javac")),
                required(values, "release"),
                Duration.ofMillis(timeoutMs));
        return new Request(
                CommitSha.of(required(values, "commit")),
                Path.of(required(values, "source")),
                Path.of(required(values, "db")),
                Path.of(required(values, "report")),
                config);
    }

    /** The arguments for a run, the inverse of {@link #parse}. */
    static List<String> arguments(CommitSha commit, Path source, Path db, Path report, IndexerConfig config) {
        List<String> args = new ArrayList<>(List.of(
                "--commit",
                commit.hex(),
                "--source",
                source.toString(),
                "--work",
                config.workRoot().toString(),
                "--db",
                db.toString(),
                "--report",
                report.toString(),
                "--javac",
                config.javac().toString(),
                "--release",
                config.javaRelease(),
                "--generation-timeout-ms",
                Long.toString(config.generationTimeout().toMillis())));
        config.bazelCache().ifPresent(cache -> args.addAll(List.of("--bazel-cache", cache.toString())));
        config.immutables()
                .ifPresent(p ->
                        args.addAll(List.of("--immutables", p.coordinate() + ":" + p.version() + ":" + p.sha256())));
        return args;
    }

    private static String required(Map<String, String> values, String name) {
        String value = values.get(name);
        if (value == null) {
            throw new IllegalArgumentException("missing --" + name);
        }
        return value;
    }

    private static ImmutablesProcessor immutables(String value) {
        int sha = value.lastIndexOf(':');
        int version = sha > 0 ? value.lastIndexOf(':', sha - 1) : -1;
        if (version <= 0) {
            throw new IllegalArgumentException("--immutables must be <coordinate>:<version>:<sha256>: " + value);
        }
        return new ImmutablesProcessor(
                value.substring(0, version), value.substring(version + 1, sha), value.substring(sha + 1));
    }

    /** Calls {@code onParentGone} once {@code parent} ends or fails, on a daemon thread. */
    private static void watchParent(InputStream parent, Runnable onParentGone) {
        Thread.ofPlatform().daemon().name("index-parent-watch").start(() -> {
            byte[] buffer = new byte[256];
            try {
                while (parent.read(buffer) >= 0) {
                    // The parent never writes: anything read is ignored
                }
            } catch (IOException e) {
                // A broken pipe is a gone parent too
            }
            onParentGone.run();
        });
    }
}
