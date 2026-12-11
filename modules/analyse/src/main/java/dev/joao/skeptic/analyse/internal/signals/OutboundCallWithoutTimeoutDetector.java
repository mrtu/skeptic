package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code outbound-call-without-timeout}: a changed method with an added call to an HTTP client (the rules'
 * {@code httpTypes} and {@code httpTypeNames}) in a file that sets no timeout: no call, resolved or written, to one of
 * the rules' {@code timeoutMethods} anywhere in the file at the head. "Nearby" is the file, since a client is often
 * built in a constructor or a field and used in a method. One signal per method, at its first such call. Needs the
 * head's index.
 */
public final class OutboundCallWithoutTimeoutDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.OUTBOUND_CALL_WITHOUT_TIMEOUT;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.HEAD;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        HeadFiles files = new HeadFiles(context, sources);
        Map<RepoPath, Boolean> timeoutInFile = new HashMap<>();
        SignalRules rules = context.rules();
        for (SymbolFact member : new Members(context).changedCallables(notes)) {
            if (notes.full()) {
                break;
            }
            RepoPath path = member.location().path();
            Optional<HeadLines> lines = files.lines(path);
            if (lines.isEmpty()) {
                continue;
            }
            Optional<ReferenceFact> call = files.callsIn(member).stream()
                    .filter(r -> rules.isHttp(r.target())
                            && !rules.isTimeoutMethod(SignalRules.memberName(r.target()))
                            && lines.get().isAdded(r.line()))
                    .findFirst();
            if (call.isEmpty() || timeoutInFile.computeIfAbsent(path, p -> setsTimeout(context, files, notes, p))) {
                continue;
            }
            notes.add(context.signal(
                    kind(),
                    Optional.of(member.id()),
                    Optional.of(path),
                    OptionalInt.of(call.get().line()),
                    "outbound call " + Quote.of(call.get().target().simpleName())
                            + " in a file that sets no timeout: check that a slow or silent server can't hold the"
                            + " caller for ever"));
        }
        return notes.detection();
    }

    /** True when the file calls or names a timeout method in its code. */
    private static boolean setsTimeout(SignalContext context, HeadFiles files, Notes notes, RepoPath path) {
        SignalRules rules = context.rules();
        boolean resolved = context.head().facts().referencesIn(context.head().commit(), path).stream()
                .anyMatch(r -> rules.isTimeoutMethod(SignalRules.memberName(r.target())));
        if (resolved) {
            return true;
        }
        Optional<JavaText> text = files.text(path);
        if (text.isEmpty()) {
            notes.add("timeouts looked for in resolved calls only, the file was not read: " + Quote.of(path.value()));
            return false;
        }
        return callsAny(text.get(), rules);
    }

    /** True when the code calls a method named like a timeout setter: the name followed by {@code (}. */
    static boolean callsAny(JavaText text, SignalRules rules) {
        int n = text.length();
        int i = 0;
        while (i < n) {
            if (!JavaText.isWord(text.code(i))) {
                i++;
                continue;
            }
            int end = i;
            while (end < n && JavaText.isWord(text.code(end))) {
                end++;
            }
            int next = text.skipSpace(end, n);
            if (next < n && text.code(next) == '(' && rules.isTimeoutMethod(text.code(i, end))) {
                return true;
            }
            i = end;
        }
        return false;
    }
}
