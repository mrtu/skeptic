package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;

/** Short helpers for building {@code InMemoryCodeFacts} scenarios. */
final class Facts {
    static final CommitSha C = CommitSha.of("c".repeat(40));
    static final CommitSha D = CommitSha.of("d".repeat(40));

    private Facts() {}

    static SymbolId s(String id) {
        return SymbolId.of(id);
    }

    /** A one-line reference from column {@code column} to {@code column + 10}. */
    static ReferenceFact ref(
            String from, String to, ReferenceKind kind, String path, int line, int column, Confidence confidence) {
        return new ReferenceFact(s(from), s(to), kind, RepoPath.of(path), line, column, line, column + 10, confidence);
    }

    static ReferenceFact ref(String from, String to, ReferenceKind kind, String path, int line) {
        return ref(from, to, kind, path, line, 1, Confidence.RESOLVED);
    }
}
