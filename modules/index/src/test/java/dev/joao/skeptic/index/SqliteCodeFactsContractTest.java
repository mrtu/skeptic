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
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

/** The real index passes the same contract as {@code InMemoryCodeFacts}, parsing {@link CodeFactsContract#SOURCES}. */
class SqliteCodeFactsContractTest extends CodeFactsContract {

    @TempDir
    Path temp;

    private @Nullable TestDatabase database;

    @Override
    protected CodeFacts index(CommitSha commit, Map<String, String> sources) {
        TestDatabase db = TestDatabase.create(IndexModule.SCHEMA);
        database = db;
        Path tree = temp.resolve("tree");
        sources.forEach((path, content) -> write(tree.resolve(path), withMethodReference(content)));
        JavaIndexer indexer = new JavaIndexer(
                db.dataSource(),
                new ScriptedProcessRunner(),
                new MutableClock(),
                IndexerConfig.jdkOnly(temp.resolve("work")));
        IndexReport report = indexer.index(commit, tree);
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        return new SqliteCodeFacts(db.dataSource());
    }

    @AfterEach
    void close() {
        if (database != null) {
            database.close();
        }
    }

    /**
     * Local adapter for a contract source bug (requested from the coordinator, IMPLEMENTATION §8.4).
     * {@code handlesMethodReferences} expects a {@code METHOD_REF} from {@code Overload#caller()} to
     * {@code process(String)}, but {@link CodeFactsContract#OVERLOAD} line 12 is the call {@code this.process("ref")},
     * which has no method reference. This writes a real one on the same line, so every other line and position
     * the contract checks stays as given.
     */
    static String withMethodReference(String content) {
        return content.replace("this.process(\"ref\");", "java.util.function.Consumer<String> ref = this::process;");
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
