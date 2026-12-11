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
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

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
 * <p>Registered for every findings test by auto-detection ({@code junit-platform.properties} and the service file of
 * these fixtures). Another module installs it the same way, or with {@code @ExtendWith(NoUnattributedEvents.class)}.
 */
public final class NoUnattributedEvents implements BeforeAllCallback, AfterEachCallback {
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

    @Override
    public void afterEach(ExtensionContext context) {
        Seen seen = seen(context);
        List<String> problems = new ArrayList<>();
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
        List<String> out = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement s = c.createStatement()) {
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
        } catch (SQLException e) {
            throw new IllegalStateException("could not read " + db, e);
        }
        return out;
    }
}
