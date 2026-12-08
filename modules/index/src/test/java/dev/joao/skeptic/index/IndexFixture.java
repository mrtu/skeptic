package dev.joao.skeptic.index;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.store.TestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** An {@code index.db} for one test, with helpers to write source trees and index them. */
final class IndexFixture implements AutoCloseable {

    final TestDatabase database = TestDatabase.create(IndexModule.SCHEMA);
    final MutableClock clock = new MutableClock();
    final Path temp;

    IndexFixture(Path temp) {
        this.temp = temp;
    }

    static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    SqliteCodeFacts facts() {
        return new SqliteCodeFacts(database.dataSource());
    }

    IndexStore store() {
        return new IndexStore(database.dataSource());
    }

    JavaIndexer indexer(IndexerConfig config, ProcessRunner processes) {
        return new JavaIndexer(database.dataSource(), processes, clock, config);
    }

    JavaIndexer jdkOnly() {
        return indexer(IndexerConfig.jdkOnly(temp.resolve("work")), new ScriptedProcessRunner());
    }

    /** Writes {@code sources} (repository path to content) under a fresh directory and returns it. */
    Path tree(String name, Map<String, String> sources) {
        Path root = temp.resolve(name);
        sources.forEach((path, content) -> write(root.resolve(path), content));
        return root;
    }

    IndexReport index(CommitSha commit, Map<String, String> sources) {
        return jdkOnly().index(commit, tree("tree-" + commit.shortHex(), sources));
    }

    static void write(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The repository root, found from the test's working directory. */
    static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException(
                    "No settings.gradle.kts above " + Path.of("").toAbsolutePath());
        }
        return dir;
    }

    @Override
    public void close() {
        database.close();
    }
}
