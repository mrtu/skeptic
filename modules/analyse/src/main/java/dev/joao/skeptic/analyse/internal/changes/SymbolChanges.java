package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.FileHunk;
import dev.joao.skeptic.analyse.changes.LayerRules;
import dev.joao.skeptic.analyse.internal.changes.Declarations.Declaration;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;

/**
 * Maps the hunks of a diff to the named symbols they touch at each side and classifies each change (DESIGN §6.3).
 * Both sides must be indexed. The rules are in the module README.
 */
final class SymbolChanges {
    private static final Comparator<ChangedSymbol> ORDER = Comparator.<ChangedSymbol, RepoPath>comparing(
                    s -> s.location().path())
            .thenComparingInt(s -> s.location().lines().start())
            .thenComparing(ChangedSymbol::id);

    /** The named symbols one side's hunks touch, by id, each with the hunks that touch it. */
    private static final class Touched {
        private final Map<SymbolId, SymbolFact> facts = new TreeMap<>();
        private final Map<SymbolId, Set<FileHunk>> hunks = new HashMap<>();

        void add(SymbolFact symbol, Optional<FileHunk> hunk) {
            facts.putIfAbsent(symbol.id(), symbol);
            Set<FileHunk> set = hunks.computeIfAbsent(symbol.id(), k -> new HashSet<>());
            hunk.ifPresent(set::add);
        }

        Set<FileHunk> hunks(SymbolId id) {
            return hunks.getOrDefault(id, Set.of());
        }
    }

    private final SideFacts base;
    private final SideFacts head;
    private final LayerRules rules;
    private final Map<FileHunk, Integer> hunkOrder = new HashMap<>();
    private final Touched baseTouched = new Touched();
    private final Touched headTouched = new Touched();
    private final List<ChangedSymbol> out = new ArrayList<>();

    private SymbolChanges(SideFacts base, SideFacts head, LayerRules rules) {
        this.base = base;
        this.head = head;
        this.rules = rules;
    }

    /** The changed symbols of the diff, sorted by file, first line and id. */
    static List<ChangedSymbol> of(PrDiff diff, SideFacts base, SideFacts head, LayerRules rules) {
        SymbolChanges changes = new SymbolChanges(base, head, rules);
        for (FileDiff file : diff.files()) {
            changes.touch(file);
        }
        changes.pair();
        List<ChangedSymbol> sorted = new ArrayList<>(changes.out);
        sorted.sort(ORDER);
        return List.copyOf(sorted);
    }

    private static boolean isJava(FileDiff file) {
        return file.basePath().filter(RepoPath::isJava).isPresent()
                || file.headPath().filter(RepoPath::isJava).isPresent();
    }

    private void touch(FileDiff file) {
        if (!isJava(file)) {
            return;
        }
        for (Hunk hunk : file.hunks()) {
            FileHunk fileHunk = new FileHunk(file.path(), hunk);
            hunkOrder.putIfAbsent(fileHunk, hunkOrder.size());
            for (DiffLine line : hunk.lines()) {
                if (line.kind() == DiffLine.Kind.REMOVED && file.basePath().isPresent()) {
                    base.file(file.basePath().get())
                            .ownerAt(line.baseLine().orElseThrow())
                            .ifPresent(s -> baseTouched.add(s, Optional.of(fileHunk)));
                } else if (line.kind() == DiffLine.Kind.ADDED && file.headPath().isPresent()) {
                    head.file(file.headPath().get())
                            .ownerAt(line.headLine().orElseThrow())
                            .ifPresent(s -> headTouched.add(s, Optional.of(fileHunk)));
                }
            }
        }
        // A renamed or copied file's types are touched even when git shows no line of them, so their move shows.
        if (file.change() == ChangeType.RENAMED || file.change() == ChangeType.COPIED) {
            file.headPath().ifPresent(p -> head.file(p).topLevel().forEach(s -> headTouched.add(s, Optional.empty())));
        }
        if (file.change() == ChangeType.RENAMED) {
            file.basePath().ifPresent(p -> base.file(p).topLevel().forEach(s -> baseTouched.add(s, Optional.empty())));
        }
    }

    private void pair() {
        Map<SymbolId, SymbolFact> unpairedBase = new LinkedHashMap<>();
        Map<SymbolId, SymbolFact> unpairedHead = new LinkedHashMap<>(headTouched.facts);
        for (SymbolFact b : baseTouched.facts.values()) {
            Optional<SymbolFact> h = head.symbol(b.id());
            if (h.isPresent()) {
                unpairedHead.remove(b.id());
                emit(b, h.get(), EnumSet.noneOf(ChangeKind.class));
            } else {
                unpairedBase.put(b.id(), b);
            }
        }
        for (Iterator<SymbolFact> it = unpairedHead.values().iterator(); it.hasNext(); ) {
            SymbolFact h = it.next();
            Optional<SymbolFact> b = base.symbol(h.id());
            if (b.isPresent()) {
                it.remove();
                emit(b.get(), h, EnumSet.noneOf(ChangeKind.class));
            }
        }
        match(unpairedBase, unpairedHead, this::signatureChanged, ChangeKind.SIGNATURE);
        match(unpairedBase, unpairedHead, this::renamed, ChangeKind.RENAMED);
        match(unpairedBase, unpairedHead, this::moved, ChangeKind.MOVED);
        for (SymbolFact b : unpairedBase.values()) {
            out.add(new ChangedSymbol(
                    Optional.of(b.id()),
                    Optional.empty(),
                    b.kind(),
                    Set.of(ChangeKind.REMOVED),
                    Optional.of(b.location()),
                    Optional.empty(),
                    hunks(baseTouched.hunks(b.id()), Set.of()),
                    rules.layer(b.location().path())));
        }
        for (SymbolFact h : unpairedHead.values()) {
            out.add(new ChangedSymbol(
                    Optional.empty(),
                    Optional.of(h.id()),
                    h.kind(),
                    Set.of(ChangeKind.ADDED),
                    Optional.empty(),
                    Optional.of(h.location()),
                    hunks(Set.of(), headTouched.hunks(h.id())),
                    rules.layer(h.location().path())));
        }
    }

    /**
     * Pairs each unpaired base symbol, in id order, with the first unpaired head symbol the test accepts, preferring
     * one that shares a hunk with it.
     */
    private void match(
            Map<SymbolId, SymbolFact> unpairedBase,
            Map<SymbolId, SymbolFact> unpairedHead,
            BiPredicate<SymbolFact, SymbolFact> test,
            ChangeKind kind) {
        for (Iterator<SymbolFact> it = unpairedBase.values().iterator(); it.hasNext(); ) {
            SymbolFact b = it.next();
            Optional<SymbolFact> h = unpairedHead.values().stream()
                    .filter(c -> test.test(b, c))
                    .min(Comparator.comparing((SymbolFact c) -> !shareHunk(b, c))
                            .thenComparing(SymbolFact::id));
            if (h.isPresent()) {
                it.remove();
                unpairedHead.remove(h.get().id());
                emit(b, h.get(), EnumSet.of(kind));
            }
        }
    }

    private boolean shareHunk(SymbolFact b, SymbolFact h) {
        return !Collections.disjoint(baseTouched.hunks(b.id()), headTouched.hunks(h.id()));
    }

    /** The same member name of the same type with other parameters, touched by the same hunk. */
    private boolean signatureChanged(SymbolFact b, SymbolFact h) {
        return b.kind() == h.kind()
                && b.kind().isCallable()
                && b.id().typeName().equals(h.id().typeName())
                && memberName(b.id()).equals(memberName(h.id()))
                && shareHunk(b, h);
    }

    /** A method of the same type with the same parameters and an equal body under a new name. */
    private boolean renamed(SymbolFact b, SymbolFact h) {
        return b.kind() == h.kind()
                && b.kind().isCallable()
                && b.id().typeName().equals(h.id().typeName())
                && parameters(b.id()).equals(parameters(h.id()))
                && !memberName(b.id()).equals(memberName(h.id()))
                && equalBodies(b, h);
    }

    /** The same member under another type, or a type of the same simple name elsewhere, with an equal body. */
    private boolean moved(SymbolFact b, SymbolFact h) {
        if (b.kind() != h.kind()) {
            return false;
        }
        boolean sameName = b.id().isType()
                ? b.name().equals(h.name())
                : b.id().member().equals(h.id().member()) && !b.id().typeName().equals(h.id().typeName());
        return sameName && equalBodies(b, h);
    }

    private boolean equalBodies(SymbolFact b, SymbolFact h) {
        Optional<Declaration> db = base.declaration(b);
        Optional<Declaration> dh = head.declaration(h);
        return db.isPresent()
                && dh.isPresent()
                && db.get().body().equals(dh.get().body());
    }

    private static String memberName(SymbolId id) {
        String member = id.member();
        int paren = member.indexOf('(');
        return paren < 0 ? member : member.substring(0, paren);
    }

    private static String parameters(SymbolId id) {
        String member = id.member();
        int paren = member.indexOf('(');
        return paren < 0 ? "" : member.substring(paren);
    }

    /** Adds the pair with the given kinds and every difference found, unless nothing differs. */
    private void emit(SymbolFact b, SymbolFact h, Set<ChangeKind> given) {
        Set<ChangeKind> kinds = EnumSet.noneOf(ChangeKind.class);
        kinds.addAll(given);
        kinds.addAll(differences(b, h, !given.isEmpty()));
        if (kinds.isEmpty()) {
            return;
        }
        out.add(new ChangedSymbol(
                Optional.of(b.id()),
                Optional.of(h.id()),
                h.kind(),
                kinds,
                Optional.of(b.location()),
                Optional.of(h.location()),
                hunks(baseTouched.hunks(b.id()), headTouched.hunks(h.id())),
                rules.layer(h.location().path())));
    }

    /**
     * What differs between the two declarations. When nothing does by the facts and the normalised code, a textual
     * difference (comments, or source that can't be read) counts as {@link ChangeKind#BODY}, unless the pair already
     * has a kind.
     */
    private Set<ChangeKind> differences(SymbolFact b, SymbolFact h, boolean classified) {
        Set<ChangeKind> kinds = EnumSet.noneOf(ChangeKind.class);
        if (!b.location().path().equals(h.location().path())) {
            kinds.add(ChangeKind.MOVED);
        }
        if (!b.modifiers().equals(h.modifiers())) {
            kinds.add(ChangeKind.VISIBILITY);
        }
        if (!sorted(b.annotations()).equals(sorted(h.annotations()))) {
            kinds.add(ChangeKind.ANNOTATIONS);
        }
        Optional<Declaration> db = base.declaration(b);
        Optional<Declaration> dh = head.declaration(h);
        String tailB = db.map(Declaration::tail).orElse("");
        String tailH = dh.map(Declaration::tail).orElse("");
        if (!Declarations.shape(b).equals(Declarations.shape(h)) || !tailB.equals(tailH)) {
            kinds.add(ChangeKind.SIGNATURE);
        }
        if (db.isPresent() && dh.isPresent()) {
            if (!db.get().body().equals(dh.get().body())) {
                kinds.add(ChangeKind.BODY);
            } else if (!classified
                    && kinds.isEmpty()
                    && !db.get().raw().equals(dh.get().raw())) {
                // Only comments changed: the nearest kind there is.
                kinds.add(ChangeKind.BODY);
            }
        } else if (!classified && kinds.isEmpty()) {
            // A hunk touched it and the source can't be compared: say it changed rather than drop it.
            kinds.add(ChangeKind.BODY);
        }
        return kinds;
    }

    private static List<String> sorted(List<String> values) {
        return values.stream().sorted().toList();
    }

    private List<FileHunk> hunks(Set<FileHunk> baseHunks, Set<FileHunk> headHunks) {
        Set<FileHunk> all = new HashSet<>(baseHunks);
        all.addAll(headHunks);
        return all.stream()
                .sorted(Comparator.comparingInt(h -> hunkOrder.getOrDefault(h, Integer.MAX_VALUE)))
                .toList();
    }
}
