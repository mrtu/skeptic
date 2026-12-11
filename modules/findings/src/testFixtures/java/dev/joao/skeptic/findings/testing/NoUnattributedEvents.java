package dev.joao.skeptic.findings.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;

/**
 * Fails a test that leaves a change to a finding no recorded operation made (finding-threads §4.1): an {@code
 * UNATTRIBUTED} event, or a captured change no scope claimed, which the next scope or read would fold into one. A
 * method of the findings module that changes a finding without opening an event scope is caught by every test that
 * runs it.
 *
 * <p>It reads every database {@code TestDatabase} made since the test class started (the files under {@code
 * skeptic.test-data/db}), after each test, so a test needs no change to be covered. A database made elsewhere is not
 * read. Seed rows with {@link History#seed} rather than raw SQL, and exempt a test of the unattributed path itself
 * with {@link AllowUnattributedEvents}.
 *
 * <p>A Spring test (one the {@code SpringExtension} runs, as {@code @SpringBootTest} does) is read through its
 * context's {@link DataSource} beans too (THR review T5-1): the app's contexts run on databases {@code TestDatabase}
 * did not make. What the test added since it started counts, since a cached context's database outlives the test.
 * Spring is found by name, so the findings and workflows suites, which have none, run as before.
 *
 * <p>Registered for every findings test by auto-detection ({@code junit-platform.properties} and the service file of
 * these fixtures). Another module installs it the same way, or with {@code @ExtendWith(NoUnattributedEvents.class)}.
 */
public final class NoUnattributedEvents implements BeforeAllCallback, BeforeEachCallback, AfterEachCallback {
    private static final String SPRING_EXTENSION = "org.springframework.test.context.junit.jupiter.SpringExtension";
    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(NoUnattributedEvents.class);

    /** The databases of the class, and what the extension knows of each. */
    private static final class Seen {
        final Set<Path> before;
        final Map<Path, Long> clean = new HashMap<>();
        final Set<Path> reported = new HashSet<>();

        Seen(Set<Path> before) {
            this.before = before;
        }
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        context.getStore(NAMESPACE).put(context.getRequiredTestClass(), new Seen(Set.copyOf(databases())));
    }

    /** A Spring test's databases, with what each held that no operation claimed when the test started. */
    private record Before(Map<String, DataSource> sources, Map<String, List<String>> held) {}

    @Override
    public void beforeEach(ExtensionContext context) {
        Map<String, DataSource> sources = springDataSources(context);
        Map<String, List<String>> held = new HashMap<>();
        sources.forEach((name, source) -> unattributed(source).ifPresent(found -> held.put(name, found)));
        context.getStore(NAMESPACE).put(Before.class, new Before(sources, held));
    }

    /**
     * What the Spring test's databases gained since it started that no operation claimed, as {@link #afterEach} reports
     * it, whether or not the test is exempt. Empty for a test that is not a Spring one.
     */
    public static List<String> springProblems(ExtensionContext context) {
        Before before = context.getStore(NAMESPACE).get(Before.class, Before.class);
        if (before == null) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();
        before.sources()
                .forEach((name, source) -> unattributed(source).ifPresent(now -> {
                    List<String> added = new ArrayList<>(now);
                    before.held().getOrDefault(name, List.of()).forEach(added::remove);
                    if (!added.isEmpty()) {
                        problems.add("the Spring DataSource " + name + ": " + String.join(", ", added));
                    }
                }));
        return problems;
    }

    /**
     * The {@link DataSource} beans of the test's Spring context, empty when the test is not run by the {@code
     * SpringExtension} or its context cannot be had. Spring is reached by reflection: this fixture does not need it.
     */
    static Map<String, DataSource> springDataSources(ExtensionContext context) {
        if (!spring(context.getRequiredTestClass())) {
            return Map.of();
        }
        try {
            Class<?> extension = Class.forName(SPRING_EXTENSION);
            Object app = extension
                    .getMethod("getApplicationContext", ExtensionContext.class)
                    .invoke(null, context);
            Object beans =
                    app.getClass().getMethod("getBeansOfType", Class.class).invoke(app, DataSource.class);
            Map<String, DataSource> out = new HashMap<>();
            if (beans instanceof Map<?, ?> map) {
                map.forEach((k, v) -> {
                    if (v instanceof DataSource d) {
                        out.put(String.valueOf(k), d);
                    }
                });
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError noContext) {
            // No Spring here, or a context that failed to load: the test reports that itself
            return Map.of();
        }
    }

    /** Whether the SpringExtension runs the class, declared on it, an enclosing class or a meta-annotation. */
    private static boolean spring(Class<?> testClass) {
        for (Class<?> c = testClass; c != null; c = c.getEnclosingClass()) {
            for (ExtendWith with : AnnotationSupport.findRepeatableAnnotations(c, ExtendWith.class)) {
                for (Class<?> e : with.value()) {
                    if (e.getName().equals(SPRING_EXTENSION)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** {@link #unattributed(Connection)} of a context's database, empty when it cannot be read: a closed context. */
    private static Optional<List<String>> unattributed(DataSource source) {
        try (Connection c = source.getConnection()) {
            return Optional.of(unattributed(c));
        } catch (SQLException | RuntimeException closed) {
            return Optional.empty();
        }
    }

    @Override
    public void afterEach(ExtensionContext context) {
        Seen seen = seen(context);
        List<String> problems = new ArrayList<>(springProblems(context));
        for (Path db : databases()) {
            if (seen.before.contains(db) || seen.reported.contains(db)) {
                continue;
            }
            long stamp = stamp(db);
            if (Long.valueOf(stamp).equals(seen.clean.get(db))) {
                continue;
            }
            List<String> found = unattributed(db);
            if (found.isEmpty()) {
                seen.clean.put(db, stamp);
            } else {
                seen.reported.add(db);
                problems.add(db.getFileName() + ": " + String.join(", ", found));
            }
        }
        // An exempt test's databases are its own to leave unattributed: no later test of the class answers for them
        if (!problems.isEmpty() && !allowed(context)) {
            throw new AssertionError("the test changed findings outside any recorded operation, so their history"
                    + " says UNATTRIBUTED (open an event scope in the method that made the change, or seed with"
                    + " History.seed): " + String.join("; ", problems));
        }
    }

    private static boolean allowed(ExtensionContext context) {
        return context.getRequiredTestClass().isAnnotationPresent(AllowUnattributedEvents.class)
                || context.getTestMethod()
                        .map(m -> m.isAnnotationPresent(AllowUnattributedEvents.class))
                        .orElse(false);
    }

    private static Seen seen(ExtensionContext context) {
        Class<?> testClass = context.getRequiredTestClass();
        Optional<ExtensionContext> c = Optional.of(context);
        while (c.isPresent()) {
            Seen s = c.get().getStore(NAMESPACE).get(testClass, Seen.class);
            if (s != null) {
                return s;
            }
            c = c.get().getParent();
        }
        return new Seen(Set.of());
    }

    /** Where {@code TestDatabase} puts its files. */
    static Path directory() {
        String base = System.getProperty("skeptic.test-data", System.getProperty("java.io.tmpdir") + "/skeptic-test");
        return Path.of(base, "db");
    }

    private static List<Path> databases() {
        Path dir = directory();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".db")).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Changes when the database or its write-ahead log does. */
    private static long stamp(Path db) {
        long stamp = 0;
        for (Path f : List.of(db, db.resolveSibling(db.getFileName() + "-wal"))) {
            try {
                if (Files.exists(f)) {
                    stamp = stamp * 31
                            + Files.size(f) * 17
                            + Files.getLastModifiedTime(f).toMillis();
                }
            } catch (IOException gone) {
                // Deleted while read: nothing to check
            }
        }
        return stamp;
    }

    /**
     * What the database holds that no operation claimed: each kind of captured change outside a scope, and the {@code
     * UNATTRIBUTED} events. Empty for a database without the history tables.
     */
    static List<String> unattributed(Path db) {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath())) {
            return unattributed(c);
        } catch (SQLException e) {
            throw new IllegalStateException("could not read " + db, e);
        }
    }

    /** {@link #unattributed(Path)} over an open connection. */
    private static List<String> unattributed(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement()) {
            try (ResultSet tables = s.executeQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'finding_change'")) {
                if (!tables.next() || tables.getInt(1) == 0) {
                    return out;
                }
            }
            try (ResultSet rs = s.executeQuery("""
                    SELECT table_name, op, COUNT(*) FROM finding_change
                    WHERE scope_id IS NULL AND length(finding_key) = 26
                    GROUP BY table_name, op ORDER BY table_name, op
                    """)) {
                while (rs.next()) {
                    out.add(rs.getInt(3) + " " + rs.getString(2) + " on " + rs.getString(1) + " in no scope");
                }
            }
            try (ResultSet rs = s.executeQuery("""
                    SELECT COUNT(*) FROM finding_event WHERE actor_kind = 'UNATTRIBUTED'
                    """)) {
                if (rs.next() && rs.getInt(1) > 0) {
                    out.add(rs.getInt(1) + " UNATTRIBUTED event(s)");
                }
            }
        }
        return out;
    }
}
