package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import org.junit.jupiter.api.Test;

/**
 * References, callees and overrides say when they were cut at the result limit (FIX-18 F15-2, M3-2), as callers,
 * paths and the diff do: a method with 1,200 overrides must not list 1,000 as if complete.
 */
class ResultLimitsTest {
    static final String T = "x.T#t()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);

    private GraphCodeIntel limitedTo(int results) {
        return new GraphCodeIntel(facts, new GraphLimits(16, results, 100));
    }

    /** {@code n} methods that each call {@link #T} once, and {@code T} calling each of them back. */
    private void calls(int n) {
        at.method(T, "T.java", 1, 100);
        for (int i = 0; i < n; i++) {
            String other = "x.C" + i + "#c()";
            at.method(other, "C" + i + ".java", 1, 3)
                    .call(other, T, "C" + i + ".java", 2)
                    .call(T, other, "T.java", 2 + i);
        }
    }

    /** {@code n} overrides of {@link #T}, each one level down. */
    private void overrides(int n) {
        at.method(T, "T.java", 1, 3);
        for (int i = 0; i < n; i++) {
            String sub = "x.S" + i + "#t()";
            at.method(sub, "S" + i + ".java", 1, 3).override(sub, T);
        }
    }

    @Test
    void referencesCutAtTheLimitSayTheyAreTruncated() {
        calls(3);

        ReferenceResult cut = limitedTo(2).searchReferences(C, s(T));
        ReferenceResult whole = limitedTo(3).searchReferences(C, s(T));

        assertThat(cut.references()).hasSize(2);
        assertThat(cut.truncated()).isTrue();
        assertThat(whole.references()).extracting(ReferenceFact::from).hasSize(3);
        assertThat(whole.truncated()).as("exactly the limit is complete").isFalse();
        assertThat(limitedTo(2).references(C, s(T))).isEqualTo(cut.references());
    }

    @Test
    void calleesCutAtTheLimitSayTheyAreTruncated() {
        calls(3);

        CalleeResult cut = limitedTo(2).searchCallees(C, s(T));
        CalleeResult whole = limitedTo(3).searchCallees(C, s(T));

        assertThat(cut.sites()).extracting(CallSite::callee).containsExactly(s("x.C0#c()"), s("x.C1#c()"));
        assertThat(cut.truncated()).isTrue();
        assertThat(whole.sites()).hasSize(3);
        assertThat(whole.truncated()).isFalse();
        assertThat(limitedTo(2).callees(C, s(T))).isEqualTo(cut.sites());
    }

    @Test
    void overridesCutAtTheLimitSayTheyAreTruncated() {
        overrides(3);

        OverrideResult cut = limitedTo(2).searchOverrides(C, s(T));
        OverrideResult whole = limitedTo(3).searchOverrides(C, s(T));

        assertThat(cut.overrides()).hasSize(2);
        assertThat(cut.truncated()).isTrue();
        assertThat(whole.overrides()).extracting(SymbolFact::id).hasSize(3);
        assertThat(whole.truncated()).isFalse();
        assertThat(limitedTo(2).overrides(C, s(T))).isEqualTo(cut.overrides());
    }

    @Test
    void emptyAnswersAreNotTruncated() {
        at.method(T, "T.java", 1, 3);

        assertThat(limitedTo(1).searchReferences(C, s(T)).truncated()).isFalse();
        assertThat(limitedTo(1).searchCallees(C, s(T)).truncated()).isFalse();
        assertThat(limitedTo(1).searchOverrides(C, s(T)).truncated()).isFalse();
    }
}
