package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.annotation.ResolvedRef.State;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.LineMapper.MappedRange;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves a ref without a quoted-text hash against a head ({@code docs/design/code-refs-and-annotations.md} §2.6):
 *
 * <ul>
 *   <li><b>Lines and files</b> by line arithmetic over git's diff between the two commits ({@link LineMapper}):
 *       {@code UNCHANGED} or {@code MOVED} when every line maps, {@code CODE_CHANGED} when they sit in a changed hunk
 *       (placed between the nearest lines that still map), {@code LOST} when the file or the lines are gone.
 *   <li><b>Symbols</b> by id in the index at the target commit, then by a renamed signature's new id, so their lines
 *       follow a moved declaration. A symbol the ready index has at neither commit is {@code UNRESOLVED}, as is any
 *       symbol while the index is not ready.
 *   <li><b>Edges</b> when both ends do and the index has a call, dispatch or reference from the caller to the callee.
 *       The site is the reference row nearest the old site carried by lines. A call the index does not have at the
 *       ref's own commit (an edge by name or the overlay's) is kept as it is. A call gone at another commit is
 *       {@code LOST}.
 * </ul>
 *
 * <p>A ref at its target commit is {@code CURRENT}. {@code inDiff} is left false: the page sets it from the PR's files.
 * Lines and file results are pure git over immutable commits, so they are cached by (ref, target commit).
 */
final class RefResolver {

    /** How far either side of a changed range a line that still maps is looked for. */
    static final int NEIGHBOUR_SEARCH = 200;

    /** The most git results kept. */
    static final int CACHE_MAX = 20_000;

    private final LineMapper lines;
    private final GitObjects git;
    private final CodeFacts facts;

    private final Map<Key, ResolvedRef> cache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, ResolvedRef> eldest) {
            return size() > CACHE_MAX;
        }
    };

    private record Key(CodeRef ref, CommitSha target) {}

    RefResolver(LineMapper lines, GitObjects git, CodeFacts facts) {
        this.lines = lines;
        this.git = git;
        this.facts = facts;
    }

    /** The commit a ref of this side sits at for a head. */
    static CommitSha target(Side side, CommitSha head, CommitSha mergeBase) {
        return side == Side.HEAD ? head : mergeBase;
    }

    /**
     * The ref resolved against {@code head} (a BASE ref against {@code mergeBase}).
     *
     * @param renames a changed signature's base id and head id, from the plan of the head
     */
    ResolvedRef resolve(CodeRef ref, CommitSha head, CommitSha mergeBase, Map<SymbolId, SymbolId> renames) {
        CommitSha target = target(ref.side(), head, mergeBase);
        return switch (ref.anchoring()) {
            case FILE, LINES -> cached(ref, target);
            case SYMBOL -> symbol(ref, target, renames);
            case EDGE -> edge(ref, target, renames);
        };
    }

    private ResolvedRef cached(CodeRef ref, CommitSha target) {
        if (ref.commit().equals(target)) {
            return ResolvedRef.placed(State.CURRENT, ref, false);
        }
        Key key = new Key(ref, target);
        synchronized (cache) {
            ResolvedRef hit = cache.get(key);
            if (hit != null) {
                return hit;
            }
        }
        ResolvedRef resolved = ref.lines().isPresent() ? lines(ref, target) : file(ref, target);
        synchronized (cache) {
            cache.put(key, resolved);
        }
        return resolved;
    }

    private ResolvedRef file(CodeRef ref, CommitSha target) {
        RepoPath path = ref.path().orElseThrow();
        if (exists(target, path)) {
            return ResolvedRef.placed(State.UNCHANGED, CodeRef.file(target, ref.side(), path), false);
        }
        return lost("The file is gone at " + target.shortHex());
    }

    private ResolvedRef lines(CodeRef ref, CommitSha target) {
        RepoPath path = ref.path().orElseThrow();
        LineRange range = ref.lines().orElseThrow();
        try {
            Optional<MappedRange> mapped = lines.map(path, range, ref.commit(), target);
            if (mapped.isPresent()) {
                MappedRange m = mapped.get();
                boolean same = m.path().equals(path) && m.lines().equals(range);
                return ResolvedRef.placed(
                        same ? State.UNCHANGED : State.MOVED,
                        CodeRef.lines(target, ref.side(), m.path(), m.lines()),
                        false);
            }
            return changed(ref, path, range, target);
        } catch (RuntimeException e) {
            return lost("Git could not carry the lines to " + target.shortHex());
        }
    }

    /** Lines that do not all map: inside a changed hunk, placed between the nearest lines that still map. */
    private ResolvedRef changed(CodeRef ref, RepoPath path, LineRange range, CommitSha target) {
        Optional<MappedRange> before = nearest(ref, path, range.start() - 1, -1, target);
        Optional<MappedRange> after = nearest(ref, path, range.end() + 1, 1, target);
        if (before.isEmpty() && after.isEmpty()) {
            return lost(
                    exists(target, path)
                            ? "The lines changed at " + target.shortHex()
                            : "The file is gone at " + target.shortHex());
        }
        RepoPath at =
                before.isPresent() ? before.get().path() : after.orElseThrow().path();
        int end = after.isPresent()
                ? after.get().lines().start() - 1
                : before.orElseThrow().lines().end() + 1;
        int start = before.isPresent() ? before.get().lines().end() + 1 : end;
        if (start < 1 || end < start) {
            return lost("The lines are gone at " + target.shortHex());
        }
        end = Math.min(end, start + CodeRef.SPAN_MAX - 1);
        return ResolvedRef.placed(
                State.CODE_CHANGED, CodeRef.lines(target, ref.side(), at, LineRange.of(start, end)), false);
    }

    /** The first line from {@code from}, going by {@code step}, that maps, at most {@value #NEIGHBOUR_SEARCH} away. */
    private Optional<MappedRange> nearest(CodeRef ref, RepoPath path, int from, int step, CommitSha target) {
        for (int i = 0; i < NEIGHBOUR_SEARCH; i++) {
            int line = from + i * step;
            if (line < 1 || line > CodeRef.LINE_MAX) {
                return Optional.empty();
            }
            Optional<MappedRange> mapped = lines.map(path, LineRange.line(line), ref.commit(), target);
            if (mapped.isPresent()) {
                return mapped;
            }
        }
        return Optional.empty();
    }

    private ResolvedRef symbol(CodeRef ref, CommitSha target, Map<SymbolId, SymbolId> renames) {
        if (!ready(target)) {
            return notReady(target);
        }
        SymbolId id = ref.symbol().orElseThrow();
        Optional<SymbolFact> found = declared(target, id, renames);
        if (found.isEmpty()) {
            boolean wasThere = !ref.commit().equals(target)
                    && ready(ref.commit())
                    && facts.symbol(ref.commit(), id).isPresent();
            return wasThere
                    ? lost("The symbol is gone at " + target.shortHex())
                    : ResolvedRef.unplaced(State.UNRESOLVED, "The index has no declaration of this symbol");
        }
        SymbolFact fact = found.get();
        CodeRef at;
        try {
            at = CodeRef.declaration(
                    target,
                    ref.side(),
                    fact.id(),
                    fact.location().path(),
                    fact.location().lines());
        } catch (IllegalArgumentException e) {
            return ResolvedRef.unplaced(State.UNRESOLVED, "The declaration cannot be shown as a code ref");
        }
        if (ref.commit().equals(target)) {
            return ResolvedRef.placed(State.CURRENT, at, false);
        }
        boolean elsewhere = ref.lines().isPresent()
                && !(ref.lines().equals(at.lines()) && ref.path().equals(at.path()));
        boolean moved = !fact.id().equals(id) || elsewhere;
        return ResolvedRef.placed(moved ? State.MOVED : State.UNCHANGED, at, false);
    }

    private ResolvedRef edge(CodeRef ref, CommitSha target, Map<SymbolId, SymbolId> renames) {
        if (!ready(target)) {
            return notReady(target);
        }
        SymbolId caller = ref.symbol().orElseThrow();
        SymbolId callee = ref.callee().orElseThrow();
        SymbolId newCaller =
                declared(target, caller, renames).map(SymbolFact::id).orElse(caller);
        SymbolId newCallee = facts.symbol(target, callee).isPresent()
                ? callee
                : Optional.ofNullable(renames.get(callee)).orElse(callee);
        Set<SymbolId> targets = new HashSet<>();
        targets.add(newCallee);
        targets.addAll(facts.overrides(target, newCallee));
        List<ReferenceFact> rows = facts.referencesFrom(target, newCaller).stream()
                .filter(r -> targets.contains(r.target()))
                .toList();
        boolean current = ref.commit().equals(target);
        if (rows.isEmpty()) {
            return current
                    ? ResolvedRef.placed(State.CURRENT, ref, false)
                    : lost("The call is gone at " + target.shortHex());
        }
        Optional<Integer> oldSite = oldSite(ref, target);
        ReferenceFact row = rows.stream()
                .min(Comparator.comparingInt((ReferenceFact r) ->
                                oldSite.map(l -> Math.abs(r.line() - l)).orElse(0))
                        .thenComparing(r -> r.path().value())
                        .thenComparingInt(ReferenceFact::line))
                .orElseThrow();
        CodeRef at;
        try {
            at = CodeRef.call(
                    target,
                    ref.side(),
                    newCaller,
                    newCallee,
                    row.path(),
                    LineRange.of(row.line(), Math.max(row.line(), row.endLine())));
        } catch (IllegalArgumentException e) {
            return current
                    ? ResolvedRef.placed(State.CURRENT, ref, false)
                    : lost("The call site cannot be shown as a code ref");
        }
        if (current) {
            return ResolvedRef.placed(State.CURRENT, at, false);
        }
        boolean same = at.path().equals(ref.path()) && at.lines().equals(ref.lines()) && newCaller.equals(caller);
        return ResolvedRef.placed(same ? State.UNCHANGED : State.MOVED, at, false);
    }

    /** The old call site's first line carried to the target by lines, or as it is at the same commit. */
    private Optional<Integer> oldSite(CodeRef ref, CommitSha target) {
        if (ref.path().isEmpty() || ref.lines().isEmpty()) {
            return Optional.empty();
        }
        if (ref.commit().equals(target)) {
            return Optional.of(ref.lines().get().start());
        }
        try {
            return lines.map(ref.path().get(), LineRange.line(ref.lines().get().start()), ref.commit(), target)
                    .map(m -> m.lines().start());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private Optional<SymbolFact> declared(CommitSha target, SymbolId id, Map<SymbolId, SymbolId> renames) {
        Optional<SymbolFact> found = facts.symbol(target, id);
        if (found.isPresent()) {
            return found;
        }
        return Optional.ofNullable(renames.get(id)).flatMap(renamed -> facts.symbol(target, renamed));
    }

    private boolean ready(CommitSha commit) {
        return facts.status(commit)
                .filter(s -> s.state() == IndexStatus.State.READY)
                .isPresent();
    }

    private boolean exists(CommitSha commit, RepoPath path) {
        try {
            return git.blobSize(commit, path).isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static ResolvedRef notReady(CommitSha target) {
        return ResolvedRef.unplaced(State.UNRESOLVED, "The index is not ready at " + target.shortHex());
    }

    private static ResolvedRef lost(String reason) {
        return ResolvedRef.unplaced(State.LOST, reason);
    }
}
