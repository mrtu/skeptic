package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.CodeFactsContract;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.store.TestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

/** The real index passes the same contract as {@code InMemoryCodeFacts}, parsing {@link CodeFactsContract#SOURCES}. */
class SqliteCodeFactsContractTest extends CodeFactsContract {

    @TempDir
    Path temp;

    private final List<TestDatabase> databases = new ArrayList<>();

    @Override
    protected CodeFacts index(CommitSha commit, Map<String, String> sources) {
        TestDatabase db = TestDatabase.create(IndexModule.SCHEMA);
        databases.add(db);
        Path tree = temp.resolve("tree-" + commit.shortHex());
        sources.forEach((path, content) -> write(tree.resolve(path), content));
        JavaIndexer indexer = new JavaIndexer(
                db.dataSource(),
                new ScriptedProcessRunner(),
                new MutableClock(),
                IndexerConfig.jdkOnly(temp.resolve("work")));
        IndexReport report = indexer.index(commit, tree);
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        return new SqliteCodeFacts(db.dataSource());
    }

    @Override
    protected Optional<CodeFacts> indexEntryPoints(CommitSha commit, Map<String, String> sources) {
        return Optional.of(index(commit, sources));
    }

    @AfterEach
    void close() {
        databases.forEach(TestDatabase::close);
    }

    private static void write(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
