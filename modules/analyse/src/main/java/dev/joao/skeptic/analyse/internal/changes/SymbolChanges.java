package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.FileHunk;
import dev.joao.skeptic.analyse.changes.Layer;
import dev.joao.skeptic.analyse.internal.changes.Declarations.Declaration;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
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
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Maps the hunks of a diff to the named symbols they touch at each side and classifies each change (DESIGN §6.3).
 * Both sides must be indexed. The rules are in the module README.
 */
final class SymbolChanges {
    private static final Comparator<ChangedSymbol> ORDER = Comparator.<ChangedSymbol, RepoPath>comparing(
                    s -> s.location().path())
            .thenComparingInt(s -> s.location().lines().start())
            .thenComparing(ChangedSymbol::id);

    /**
     * The named symbols one side's hunks touch, by id, each with the hunks that touch it. Hunks are known by their
     * position in the diff, never hashed by content.
     */
    private static final class Touched {
        private final Map<SymbolId, SymbolFact> facts = new TreeMap<>();
        private final Map<SymbolId, Set<Integer>> hunks = new HashMap<>();
        private final Set<SymbolId> outside = new HashSet<>();

        void add(SymbolFact symbol, Optional<Integer> hunk) {
            facts.putIfAbsent(symbol.id(), symbol);
            Set<Integer> set = hunks.computeIfAbsent(symbol.id(), k -> new TreeSet<>());
            hunk.ifPresent(set::add);
        }

        Set<Integer> hunks(SymbolId id) {
            return hunks.getOrDefault(id, Set.of());
        }
    }

    private final SideFacts base;
    private final SideFacts head;
    private final Function<RepoPath, Layer> layers;
    private final Predicate<RepoPath> symbolsKnown;
    private final List<FileHunk> hunkList = new ArrayList<>();
    private final Map<RepoPath, RepoPath> renamed = new HashMap<>();
    private final Map<SymbolId, SymbolId> movedTypes = new HashMap<>();
    private final Touched baseTouched = new Touched();
    private final Touched headTouched = new Touched();
    private final List<ChangedSymbol> out = new ArrayList<>();

    private SymbolChanges(
            SideFacts base, SideFacts head, Function<RepoPath, Layer> layers, Predicate<RepoPath> symbolsKnown) {
        this.base = base;
        this.head = head;
        this.layers = layers;
        this.symbolsKnown = symbolsKnown;
    }

    /**
     * The changed symbols of the diff, sorted by file, first line and id.
     *
     * @param layers the layer of a file at either side
     * @param symbolsKnown false for a diff path whose symbols the index may have skipped: nothing of it is listed
     */
    static List<ChangedSymbol> of(
            PrDiff diff,
            SideFacts base,
            SideFacts head,
            Function<RepoPath, Layer> layers,
            Predicate<RepoPath> symbolsKnown) {
        SymbolChanges changes = new SymbolChanges(base, head, layers, symbolsKnown);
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
        if (!isJava(file) || !symbolsKnown.test(file.path())) {
            return;
        }
        if (file.change() == ChangeType.RENAMED
                && file.basePath().isPresent()
                && file.headPath().isPresent()) {
            renamed.put(file.basePath().get(), file.headPath().get());
        }
        for (Hunk hunk : file.hunks()) {
            int index = hunkList.size();
            hunkList.add(new FileHunk(file.path(), hunk));
            Optional<Integer> at = Optional.of(index);
            for (DiffLine line : hunk.lines()) {
                if (line.kind() == DiffLine.Kind.REMOVED && file.basePath().isPresent()) {
                    touchLine(
                            base,
                            baseTouched,
                            file.basePath().get(),
                            line.baseLine().orElseThrow(),
                            line,
                            at);
                } else if (line.kind() == DiffLine.Kind.ADDED && file.headPath().isPresent()) {
                    touchLine(
                            head,
                            headTouched,
                            file.headPath().get(),
                            line.headLine().orElseThrow(),
                            line,
                            at);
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

    /**
     * Touches every named symbol that owns the line. A line of code outside every declaration (a package or import)
     * touches the file's top-level types instead, since it can change what their names mean. A blank or comment line
     * there touches nothing.
     */
    private static void touchLine(
            SideFacts side, Touched touched, RepoPath path, int lineNumber, DiffLine line, Optional<Integer> hunk) {
        SideFacts.FileSymbols symbols = side.file(path);
        List<SymbolFact> owners = symbols.ownersAt(lineNumber);
        if (!owners.isEmpty()) {
            owners.forEach(s -> touched.add(s, hunk));
            return;
        }
        if (!side.holdsCode(path, lineNumber, line.text())) {
            return;
        }
        for (SymbolFact type : symbols.topLevel()) {
            touched.add(type, hunk);
            touched.outside.add(type.id());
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
        match(unpairedBase, unpairedHead, SymbolChanges::signatureKey, this::signatureChanged, ChangeKind.SIGNATURE);
        match(unpairedBase, unpairedHead, SymbolChanges::renameKey, this::renamed, ChangeKind.RENAMED);
        match(unpairedBase, unpairedHead, SymbolChanges::typeKey, this::movedType, ChangeKind.MOVED);
        matchMembersOfMovedTypes(unpairedBase, unpairedHead);
        match(unpairedBase, unpairedHead, SymbolChanges::memberKey, this::movedMember, ChangeKind.MOVED);
        for (SymbolFact b : unpairedBase.values()) {
            out.add(new ChangedSymbol(
                    Optional.of(b.id()),
                    Optional.empty(),
                    b.kind(),
                    Set.of(ChangeKind.REMOVED),
                    Optional.of(b.location()),
                    Optional.empty(),
                    hunks(baseTouched.hunks(b.id()), Set.of()),
                    layers.apply(b.location().path())));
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
                    layers.apply(h.location().path())));
        }
    }

    /**
     * Pairs each unpaired base symbol, in id order, with the unpaired head symbol the test accepts, preferring one
     * that shares a hunk with it, then one with an equal body, then the nearest declaration, then the smallest id.
     * Only head symbols of the same key are tried: the key holds what the test needs equal, so a pass takes time in
     * proportion to the symbols rather than to base times head.
     */
    private void match(
            Map<SymbolId, SymbolFact> unpairedBase,
            Map<SymbolId, SymbolFact> unpairedHead,
            BiFunction<SideFacts, SymbolFact, Optional<List<Object>>> key,
            BiPredicate<SymbolFact, SymbolFact> test,
            ChangeKind kind) {
        Map<List<Object>, Map<SymbolId, SymbolFact>> candidates = new HashMap<>();
        for (SymbolFact h : unpairedHead.values()) {
            key.apply(head, h)
                    .ifPresent(k -> candidates
                            .computeIfAbsent(k, x -> new LinkedHashMap<>())
                            .put(h.id(), h));
        }
        for (Iterator<SymbolFact> it = unpairedBase.values().iterator(); it.hasNext(); ) {
            SymbolFact b = it.next();
            Optional<Map<SymbolId, SymbolFact>> sameKey =
                    key.apply(base, b).map(k -> candidates.getOrDefault(k, Map.of()));
            if (sameKey.isEmpty() || sameKey.get().isEmpty()) {
                continue;
            }
            Optional<SymbolFact> h = sameKey.get().values().stream()
                    .filter(c -> test.test(b, c))
                    .min(Comparator.comparing((SymbolFact c) -> !shareHunk(b, c))
                            .thenComparing(c -> !equalBodies(b, c))
                            .thenComparingInt(c -> Math.abs(c.location().lines().start()
                                    - b.location().lines().start()))
                            .thenComparing(SymbolFact::id));
            if (h.isPresent()) {
                it.remove();
                unpairedHead.remove(h.get().id());
                sameKey.get().remove(h.get().id());
                if (b.id().isType() && kind == ChangeKind.MOVED) {
                    movedTypes.put(b.id(), h.get().id());
                }
                emit(b, h.get(), EnumSet.of(kind));
            }
        }
    }

    /**
     * Pairs each member of a moved type with the member of the same id under the type's new name, whatever its body,
     * constructors too: an abstract method or a field without an initialiser moves with its type.
     */
    private void matchMembersOfMovedTypes(
            Map<SymbolId, SymbolFact> unpairedBase, Map<SymbolId, SymbolFact> unpairedHead) {
        for (Iterator<SymbolFact> it = unpairedBase.values().iterator(); it.hasNext(); ) {
            SymbolFact b = it.next();
            if (b.id().isType()) {
                continue;
            }
            Optional<SymbolFact> h = Optional.ofNullable(movedTypes.get(SymbolId.of(b.id().typeName())))
                    .map(t -> SymbolId.of(t.typeName() + "#" + b.id().member()))
                    .flatMap(id -> Optional.ofNullable(unpairedHead.get(id)))
                    .filter(c -> c.kind() == b.kind());
            if (h.isPresent()) {
                it.remove();
                unpairedHead.remove(h.get().id());
                emit(b, h.get(), EnumSet.of(ChangeKind.MOVED));
            }
        }
    }

    /** What a signature change keeps: the kind, type and member name of a callable. */
    private static Optional<List<Object>> signatureKey(SideFacts side, SymbolFact s) {
        return s.kind().isCallable()
                ? Optional.of(List.of(s.kind(), s.id().typeName(), memberName(s.id())))
                : Optional.empty();
    }

    /** What a rename keeps: the kind, type, parameters and an informative body of a callable. */
    private static Optional<List<Object>> renameKey(SideFacts side, SymbolFact s) {
        if (!s.kind().isCallable()) {
            return Optional.empty();
        }
        return informativeBody(side, s).map(body -> List.of(s.kind(), s.id().typeName(), parameters(s.id()), body));
    }

    /** What a moved type keeps: its kind and simple name. */
    private static Optional<List<Object>> typeKey(SideFacts side, SymbolFact s) {
        return s.id().isType() ? Optional.of(List.of(s.kind(), s.name())) : Optional.empty();
    }

    /** What a moved member keeps: its kind, member id and an informative body. */
    private static Optional<List<Object>> memberKey(SideFacts side, SymbolFact s) {
        if (s.id().isType()) {
            return Optional.empty();
        }
        return informativeBody(side, s).map(body -> List.of(s.kind(), s.id().member(), body));
    }

    private static Optional<String> informativeBody(SideFacts side, SymbolFact s) {
        return side.declaration(s).filter(Declaration::informativeBody).map(Declaration::body);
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

    /** A method of the same type with the same parameters and an equal body that says something, under a new name. */
    private boolean renamed(SymbolFact b, SymbolFact h) {
        return b.kind() == h.kind()
                && b.kind().isCallable()
                && b.id().typeName().equals(h.id().typeName())
                && parameters(b.id()).equals(parameters(h.id()))
                && !memberName(b.id()).equals(memberName(h.id()))
                && equalInformativeBodies(b, h);
    }

    /**
     * A type of the same kind and simple name elsewhere: in the file git paired as a rename, or with an equal own body
     * that says something, or with the same members.
     */
    private boolean movedType(SymbolFact b, SymbolFact h) {
        if (!b.id().isType()
                || !h.id().isType()
                || b.kind() != h.kind()
                || !b.name().equals(h.name())) {
            return false;
        }
        if (h.location().path().equals(renamed.get(b.location().path()))) {
            return true;
        }
        if (equalInformativeBodies(b, h)) {
            return true;
        }
        Set<String> members = base.file(b.location().path()).memberNames(b);
        return !members.isEmpty()
                && members.equals(head.file(h.location().path()).memberNames(h));
    }

    /**
     * The same member under another type, with an equal body that says something. A constructor moves only with its
     * type, since every type's constructors share names.
     */
    private boolean movedMember(SymbolFact b, SymbolFact h) {
        if (b.id().isType() || b.kind() != h.kind()) {
            return false;
        }
        if (!b.id().member().equals(h.id().member()) || b.id().typeName().equals(h.id().typeName())) {
            return false;
        }
        if (b.kind() == SymbolKind.CONSTRUCTOR
                && !SymbolId.of(h.id().typeName()).equals(movedTypes.get(SymbolId.of(b.id().typeName())))) {
            return false;
        }
        return equalInformativeBodies(b, h);
    }

    private boolean equalBodies(SymbolFact b, SymbolFact h) {
        Optional<Declaration> db = base.declaration(b);
        Optional<Declaration> dh = head.declaration(h);
        return db.isPresent()
                && dh.isPresent()
                && db.get().body().equals(dh.get().body());
    }

    /** Equal bodies that carry information: an empty body, {@code {}} or {@code ;} pairs nothing. */
    private boolean equalInformativeBodies(SymbolFact b, SymbolFact h) {
        return equalBodies(b, h)
                && base.declaration(b).filter(Declaration::informativeBody).isPresent();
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
                layers.apply(h.location().path())));
    }

    /**
     * What differs between the two declarations. When nothing does by the facts and the normalised code, a textual
     * difference (comments, or source that can't be read) counts as {@link ChangeKind#BODY}, unless the pair already
     * has a kind, and so does a type touched by a line of code outside every declaration.
     */
    private Set<ChangeKind> differences(SymbolFact b, SymbolFact h, boolean classified) {
        Set<ChangeKind> kinds = EnumSet.noneOf(ChangeKind.class);
        if (!b.location().path().equals(h.location().path())) {
            kinds.add(ChangeKind.MOVED);
        }
        if (!b.modifiers().equals(h.modifiers())) {
            kinds.add(ChangeKind.VISIBILITY);
        }
        Optional<Declaration> db = base.declaration(b);
        Optional<Declaration> dh = head.declaration(h);
        if (!Annotations.same(b.annotations(), h.annotations())
                || (db.isPresent()
                        && dh.isPresent()
                        && !db.get().annotations().equals(dh.get().annotations()))) {
            kinds.add(ChangeKind.ANNOTATIONS);
        }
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
                    && !base.sharesLines(b)
                    && !head.sharesLines(h)
                    && !db.get().rawWithoutAnnotations().equals(dh.get().rawWithoutAnnotations())) {
                // Only comments changed: the nearest kind there is. Not for a declaration sharing its lines with
                // siblings, whose text holds theirs too.
                kinds.add(ChangeKind.BODY);
            }
        } else if (!classified && kinds.isEmpty()) {
            // A hunk touched it and the source can't be compared: say it changed rather than drop it.
            kinds.add(ChangeKind.BODY);
        }
        if (!classified
                && kinds.isEmpty()
                && (baseTouched.outside.contains(b.id()) || headTouched.outside.contains(h.id()))) {
            // An import or other line outside every declaration changed: what the type's names mean may have
            kinds.add(ChangeKind.BODY);
        }
        return kinds;
    }

    private List<FileHunk> hunks(Set<Integer> baseHunks, Set<Integer> headHunks) {
        Set<Integer> all = new TreeSet<>(baseHunks);
        all.addAll(headHunks);
        return all.stream().map(hunkList::get).toList();
    }
}
