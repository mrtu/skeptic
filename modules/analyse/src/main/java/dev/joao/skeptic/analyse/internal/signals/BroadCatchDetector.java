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
 * {@code broad-catch}: a {@code catch} of {@code Exception} or {@code Throwable} (the rules' {@code broadCatchTypes})
 * whose parameter the PR wrote, in Java code, never in a comment or a string. Diff only: the symbol is the changed
 * symbol around it when the index gives one.
 */
public final class BroadCatchDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.BROAD_CATCH;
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
            if (lines.added().isEmpty()) {
                continue;
            }
            for (Chunks.Chunk chunk : Chunks.of(sources, notes, context.head().commit(), head.get(), lines)) {
                for (CatchClause clause : CatchClauses.in(chunk.text())) {
                    int line = chunk.headLine(clause.line());
                    if (!lines.adds(line, chunk.headLine(clause.paramsEndLine()))) {
                        continue;
                    }
                    Optional<String> broad = clause.types().stream()
                            .filter(context.rules()::isBroadCatchType)
                            .findFirst();
                    if (broad.isPresent()) {
                        notes.add(context.signal(
                                kind(),
                                members.around(head.get(), line),
                                head,
                                OptionalInt.of(line),
                                "catch of " + Quote.of(broad.get())
                                        + " added: check what it handles and whether failures still surface"));
                    }
                }
            }
        }
        return notes.detection();
    }
}
