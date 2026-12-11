package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.internal.signals.CatchClauses.CatchClause;
import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code empty-catch}: a {@code catch} block with no code in it (a comment alone counts as empty) that the PR wrote
 * or emptied: one of its lines was added, or lines were removed inside it. Diff only.
 */
public final class EmptyCatchDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.EMPTY_CATCH;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        Members members = new Members(context);
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> head = file.headPath();
            if (head.isEmpty() || !head.get().isJava() || notes.full()) {
                continue;
            }
            HeadLines lines = HeadLines.of(file);
            if (!lines.touches(1, Integer.MAX_VALUE)) {
                continue;
            }
            for (Chunks.Chunk chunk : Chunks.of(sources, notes, context.head().commit(), head.get(), lines)) {
                for (CatchClause clause : CatchClauses.in(chunk.text())) {
                    int line = chunk.headLine(clause.line());
                    if (!clause.empty() || !lines.touches(line, chunk.headLine(clause.endLine()))) {
                        continue;
                    }
                    String caught = clause.types().isEmpty()
                            ? "an exception"
                            : String.join(
                                    " | ",
                                    clause.types().stream().map(Quote::of).toList());
                    notes.add(context.signal(
                            kind(),
                            members.around(head.get(), line),
                            head,
                            OptionalInt.of(line),
                            "empty catch block for " + caught
                                    + (clause.commentOnly() ? " (a comment only)" : "")
                                    + ": check that ignoring it is intended"));
                }
            }
        }
        return notes.detection();
    }
}
