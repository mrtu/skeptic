package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.LineMapper.MappedRange;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Cited lines carried to the overlay commit, and the symbols they are in there. */
final class Cited {
    private Cited() {}

    /**
     * Carries lines cited at {@code from} to the overlay commit: they must exist at {@code from}, and map unchanged
     * (the same text) to the overlay commit. Empty, with a problem, when they don't.
     *
     * @param where names {@code from} in a message, such as {@code the PR base}
     */
    static Optional<MappedRange> toOverlay(
            Check check, String label, RepoPath path, LineRange lines, CommitSha from, String where) {
        CommitSha overlay = check.overlay().orElseThrow();
        if (!within(check, label, path, lines, from, where)) {
            return Optional.empty();
        }
        Optional<MappedRange> mapped = check.sources.lines().map(path, lines, from, overlay);
        if (mapped.isEmpty()) {
            check.problems.add(label + ": " + Fields.quote(path) + " lines " + lines + " at " + where
                    + " changed or are gone at the overlay commit " + overlay.shortHex()
                    + ". Cite code the overlay describes, unchanged since then");
            return Optional.empty();
        }
        Check.Lines before = check.lines(from, path);
        Check.Lines after = check.lines(overlay, mapped.get().path());
        if (!(before instanceof Check.Lines.Text a) || !(after instanceof Check.Lines.Text b)) {
            check.problems.add(
                    label + ": " + Fields.quote(mapped.get().path()) + " can't be compared at the overlay" + " commit");
            return Optional.empty();
        }
        for (int i = 0; i < lines.length(); i++) {
            Optional<String> was = a.line(lines.start() + i);
            Optional<String> now = b.line(mapped.get().lines().start() + i);
            if (now.isEmpty() || !now.equals(was)) {
                check.problems.add(label + ": line " + (lines.start() + i) + " of " + Fields.quote(path) + " at "
                        + where + " does not have the same text at the overlay commit " + overlay.shortHex());
                return Optional.empty();
            }
        }
        return mapped;
    }

    /** Whether the lines exist in the file at the commit, with a problem when they don't. */
    static boolean within(Check check, String label, RepoPath path, LineRange lines, CommitSha at, String where) {
        Check.Lines file = check.lines(at, path);
        Optional<String> unreadable = Check.unreadable(file);
        if (unreadable.isPresent()) {
            check.problems.add(label + ": " + Fields.quote(path) + " " + unreadable.get() + " at " + where);
            return false;
        }
        int count = ((Check.Lines.Text) file).lines().size();
        if (lines.end() > count) {
            check.problems.add(label + ": line " + lines.end() + " is past the end of " + Fields.quote(path) + " at "
                    + where + ", which has " + count + " lines");
            return false;
        }
        return true;
    }

    /**
     * The innermost named declaration around a line at a commit: lambdas, anonymous and local classes count as the
     * member around them, as overlay entries and findings name members.
     */
    static Optional<SymbolId> namedAt(Check check, CommitSha commit, RepoPath path, int line) {
        List<SymbolFact> symbols = check.sources.facts().symbolsIn(commit, path);
        Map<SymbolId, SymbolFact> byId =
                symbols.stream().collect(Collectors.toMap(SymbolFact::id, Function.identity(), (a, b) -> a));
        Optional<SymbolFact> inner = symbols.stream()
                .filter(s -> s.location().lines().contains(line))
                .min(Comparator.comparingInt(s -> s.location().lines().length()));
        while (inner.isPresent() && !named(inner.get().id())) {
            inner = inner.get().enclosing().flatMap(e -> Optional.ofNullable(byId.get(e)));
        }
        return inner.map(SymbolFact::id);
    }

    /** Not a lambda, an anonymous class or anything inside one: no {@code $} followed by a digit or {@code lambda}. */
    static boolean named(SymbolId id) {
        String value = id.value();
        for (int i = value.indexOf('$'); i >= 0; i = value.indexOf('$', i + 1)) {
            if (i + 1 < value.length()
                    && (Character.isDigit(value.charAt(i + 1)) || value.startsWith("lambda", i + 1))) {
                return false;
            }
        }
        return true;
    }
}
