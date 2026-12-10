package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wave M3b review, smaller: whether a symbol is used was read as the first of its references, which sorts every one of
 * a hot symbol's references for one row (168 ms against 0.04 ms on 400,000). It is an {@code EXISTS} now.
 */
class ReferencedTest {
    private static final CommitSha A = IndexFixture.sha('a');
    private static final CommitSha NOT_INDEXED = IndexFixture.sha('b');

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @AfterEach
    void close() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    void aSymbolIsReferencedWhenTheIndexRecordedAUse() {
        fixture = new IndexFixture(temp);
        fixture.index(
                A,
                Map.of(
                        "p/Q.java",
                        "package p; class Q { void target() {} void lonely() {} void caller() { target(); } }"));
        SqliteCodeFacts facts = fixture.facts();

        assertThat(facts.isReferenced(A, SymbolId.of("p.Q#target()"))).isTrue();
        assertThat(facts.isReferenced(A, SymbolId.of("p.Q#lonely()"))).isFalse();
        assertThat(facts.isReferenced(A, SymbolId.of("p.Q#missing()"))).isFalse();
        assertThat(facts.isReferenced(NOT_INDEXED, SymbolId.of("p.Q#target()"))).isFalse();
        assertThat(facts.<Boolean>snapshot(f -> f.isReferenced(A, SymbolId.of("p.Q#target()"))))
                .isTrue();
    }

    @Test
    void theQueryReadsNoReferenceRowToAnswer() {
        assertThat(SqliteCodeFacts.REFERENCED).containsIgnoringCase("EXISTS").doesNotContainIgnoringCase("ORDER BY");
    }
}
