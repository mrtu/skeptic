package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * A call of some kind inside a loop of a changed method, a heuristic: the head's index gives the calls and their
 * targets, and a lexical scan of the method's source ({@link Loops}) gives the loops. A call counts when the call or
 * the loop's header is on an added line, so the PR wrote one or the other.
 */
abstract class LoopCallDetector implements SignalDetector {
    /** True for a call target of this detector's kind. */
    abstract boolean isTarget(SignalRules rules, SymbolId target);

    /** What one call does, for the message, such as {@code query}. */
    abstract String what();

    @Override
    public final IndexNeed needs() {
        return IndexNeed.HEAD;
    }

    @Override
    public final Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        HeadFiles files = new HeadFiles(context, sources);
        Set<String> seen = new HashSet<>();
        for (SymbolFact member : new Members(context).changedCallables(notes)) {
            if (notes.full()) {
                break;
            }
            RepoPath path = member.location().path();
            Optional<HeadLines> lines = files.lines(path);
            List<ReferenceFact> calls = files.callsIn(member).stream()
                    .filter(r -> isTarget(context.rules(), r.target()))
                    .toList();
            if (lines.isEmpty() || calls.isEmpty()) {
                continue;
            }
            Optional<JavaText> text = files.text(path);
            if (text.isEmpty()) {
                notes.add("loops not scanned, the file was not read: " + Quote.of(path.value()));
                continue;
            }
            JavaText t = text.get();
            Loops loops = Loops.in(
                    t,
                    t.lineStart(member.location().lines().start()),
                    t.lineEnd(member.location().lines().end()),
                    context.rules());
            for (ReferenceFact call : calls) {
                Optional<Loops.Loop> loop = loops.around(t.offset(call.line(), call.column()));
                if (loop.isEmpty()
                        || !(lines.get().isAdded(call.line())
                                || lines.get().isAdded(loop.get().headerLine()))
                        || !seen.add(path + ":" + call.line() + ":" + call.column() + ":" + call.target())) {
                    continue;
                }
                notes.add(context.signal(
                        kind(),
                        Optional.of(member.id()),
                        Optional.of(path),
                        OptionalInt.of(call.line()),
                        "call to " + Quote.of(call.target().simpleName()) + " inside a "
                                + loop.get().label()
                                + " (line " + loop.get().headerLine() + "), a heuristic from a lexical scan: check"
                                + " whether it makes one " + what() + " per element"));
            }
        }
        return notes.detection();
    }
}
