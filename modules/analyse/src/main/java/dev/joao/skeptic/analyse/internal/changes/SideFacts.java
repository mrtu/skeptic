package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.analyse.internal.changes.Declarations.Declaration;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** The symbols and source of one side of the diff, read once per file. */
final class SideFacts {
    /** Larger files are not read, so their declarations are compared by the index's facts alone. */
    static final long MAX_SOURCE_BYTES = 4L * 1024 * 1024;

    private final CodeFacts facts;
    private final GitObjects git;
    private final CommitSha commit;
    private final Map<RepoPath, FileSymbols> files = new HashMap<>();
    private final Map<RepoPath, Optional<String[]>> sources = new HashMap<>();
    private final Map<SymbolId, Optional<Declaration>> declarations = new HashMap<>();
    private final Map<RepoPath, Optional<BitSet>> codeLines = new HashMap<>();

    SideFacts(CodeFacts facts, GitObjects git, CommitSha commit) {
        this.facts = facts;
        this.git = git;
        this.commit = commit;
    }

    FileSymbols file(RepoPath path) {
        return files.computeIfAbsent(path, p -> new FileSymbols(facts.symbolsIn(commit, p)));
    }

    Optional<SymbolFact> symbol(SymbolId id) {
        return facts.symbol(commit, id);
    }

    /** The declaration's own text, without the named members nested in it. Empty when the source can't be read. */
    Optional<Declaration> declaration(SymbolFact symbol) {
        return declarations.computeIfAbsent(symbol.id(), id -> readDeclaration(symbol));
    }

    /** Whether the declaration shares a line with a sibling, such as two enum constants or record components. */
    boolean sharesLines(SymbolFact symbol) {
        return file(symbol.location().path()).sharesLines(symbol);
    }

    /**
     * Whether the line holds code rather than only whitespace and comments, judged over the whole file so a line
     * inside a block comment holds none. By the line's own text when the source can't be read.
     */
    boolean holdsCode(RepoPath path, int line, String text) {
        Optional<BitSet> code = codeLines.computeIfAbsent(path, p -> source(p).map(CodeLines::of));
        return code.map(c -> c.get(line))
                .orElseGet(() -> !Declarations.normalise(text, false).isEmpty());
    }

    private Optional<String[]> source(RepoPath path) {
        return sources.computeIfAbsent(path, this::read);
    }

    private Optional<Declaration> readDeclaration(SymbolFact symbol) {
        RepoPath path = symbol.location().path();
        Optional<String[]> source = source(path);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        String[] lines = source.get();
        FileSymbols file = file(path);
        LineRange range = symbol.location().lines();
        int first = Math.max(range.start(), 1);
        int last = Math.min(range.end(), lines.length);
        // The lines of nested members, marked once each rather than looked up per line
        BitSet nested = new BitSet();
        for (LineRange r : file.nestedMembers(symbol)) {
            int from = Math.max(r.start(), first);
            int to = Math.min(r.end(), last);
            if (from <= to) {
                nested.set(from, to + 1);
            }
        }
        StringBuilder own = new StringBuilder();
        for (int line = first; line <= last; line++) {
            if (!nested.get(line)) {
                own.append(lines[line - 1]).append('\n');
            }
        }
        return Optional.of(Declarations.of(symbol, own.toString(), file.sharesLines(symbol)));
    }

    private Optional<String[]> read(RepoPath path) {
        OptionalLong size = git.blobSize(commit, path);
        if (size.isEmpty() || size.getAsLong() > MAX_SOURCE_BYTES) {
            return Optional.empty();
        }
        return git.blob(commit, path).map(b -> new String(b, StandardCharsets.UTF_8).split("\r?\n", -1));
    }

    private static boolean anonymous(SymbolFact symbol) {
        return symbol.kind() == SymbolKind.LAMBDA || symbol.kind() == SymbolKind.ANONYMOUS_CLASS;
    }

    /** The symbols declared in one file. */
    static final class FileSymbols {
        /** Past this many lines the owners of a line are found by a scan rather than a table. */
        private static final int MAX_TABLE_LINES = 4_000_000;

        private final List<SymbolFact> symbols;
        private final Map<SymbolId, SymbolFact> byId = new LinkedHashMap<>();
        private final Map<SymbolId, Integer> depths = new HashMap<>();
        private Optional<List<List<SymbolFact>>> table = Optional.empty();
        private Optional<Set<SymbolId>> shared = Optional.empty();
        private Optional<List<SymbolFact>> topLevel = Optional.empty();
        private Optional<Map<SymbolId, Set<String>>> memberNames = Optional.empty();
        private Optional<Map<SymbolId, List<LineRange>>> nested = Optional.empty();

        FileSymbols(List<SymbolFact> symbols) {
            this.symbols = List.copyOf(symbols);
            symbols.forEach(s -> byId.put(s.id(), s));
        }

        boolean isEmpty() {
            return symbols.isEmpty();
        }

        List<SymbolFact> all() {
            return symbols;
        }

        /** The types declared at the top of the file. */
        List<SymbolFact> topLevel() {
            if (topLevel.isEmpty()) {
                topLevel = Optional.of(
                        symbols.stream().filter(s -> s.enclosing().isEmpty()).toList());
            }
            return topLevel.get();
        }

        /** The ids of the named members declared directly in a type, such as {@code bar(int)} and {@code x}. */
        Set<String> memberNames(SymbolFact type) {
            if (memberNames.isEmpty()) {
                Map<SymbolId, Set<String>> byType = new HashMap<>();
                for (SymbolFact s : symbols) {
                    if (!anonymous(s) && !s.id().isType()) {
                        s.enclosing()
                                .ifPresent(e -> byType.computeIfAbsent(e, k -> new HashSet<>())
                                        .add(s.id().member()));
                    }
                }
                memberNames = Optional.of(byType);
            }
            return memberNames.get().getOrDefault(type.id(), Set.of());
        }

        /**
         * The named symbols a line belongs to: the innermost declarations around it, rolled up out of any lambda or
         * anonymous class to the nearest named member, as the graph diff does. More than one when declarations tie
         * for innermost, such as enum constants or record components on one line. A declaration around them that
         * opens on the line, such as a record whose header holds its components, owns it too. Empty outside every
         * declaration.
         */
        List<SymbolFact> ownersAt(int line) {
            List<SymbolFact> innermost = innermostAt(line);
            List<SymbolFact> out = new ArrayList<>();
            Set<SymbolId> seen = new HashSet<>();
            for (SymbolFact s : innermost) {
                Optional<SymbolFact> owner = owner(s);
                owner.filter(o -> seen.add(o.id())).ifPresent(out::add);
                if (owner.isEmpty()) {
                    continue;
                }
                List<SymbolFact> chain = chain(owner.get());
                for (int i = 1;
                        i < chain.size() && chain.get(i).location().lines().start() == line;
                        i++) {
                    owner(chain.get(i)).filter(o -> seen.add(o.id())).ifPresent(out::add);
                }
            }
            return out;
        }

        private List<SymbolFact> innermostAt(int line) {
            if (table.isEmpty()) {
                table = Optional.of(buildTable());
            }
            List<List<SymbolFact>> t = table.get();
            if (t.isEmpty()) {
                return tied(symbols.stream()
                        .filter(s -> s.location().lines().contains(line))
                        .toList());
            }
            if (line < 1 || line >= t.size()) {
                return List.of();
            }
            return t.get(line);
        }

        /**
         * The innermost declarations of every line: the shortest, then the deepest, all of those that tie. Empty when
         * the file is too long for a table. Built once, in time proportional to the lines the declarations cover.
         */
        private List<List<SymbolFact>> buildTable() {
            int last = 0;
            for (SymbolFact s : symbols) {
                last = Math.max(last, s.location().lines().end());
            }
            if (last > MAX_TABLE_LINES) {
                return List.of();
            }
            List<List<SymbolFact>> t = new ArrayList<>(last + 1);
            for (int i = 0; i <= last; i++) {
                t.add(List.of());
            }
            for (SymbolFact s : symbols) {
                LineRange range = s.location().lines();
                for (int line = Math.max(range.start(), 1); line <= range.end(); line++) {
                    List<SymbolFact> current = t.get(line);
                    int order = current.isEmpty() ? -1 : compare(s, current.getFirst());
                    if (order < 0) {
                        t.set(line, List.of(s));
                    } else if (order == 0) {
                        List<SymbolFact> more = new ArrayList<>(current);
                        more.add(s);
                        t.set(line, more);
                    }
                }
            }
            return t;
        }

        /** Negative when {@code a} is more inner than {@code b}: shorter, or as long and deeper. */
        private int compare(SymbolFact a, SymbolFact b) {
            int byLength = Integer.compare(
                    a.location().lines().length(), b.location().lines().length());
            return byLength != 0 ? byLength : Integer.compare(depth(b), depth(a));
        }

        private List<SymbolFact> tied(List<SymbolFact> around) {
            if (around.isEmpty()) {
                return List.of();
            }
            SymbolFact best = around.stream().min((a, b) -> compare(a, b)).orElseThrow();
            return around.stream().filter(s -> compare(s, best) == 0).toList();
        }

        /** The nearest named symbol at or above this one, outside every lambda and anonymous class. */
        Optional<SymbolFact> owner(SymbolFact symbol) {
            List<SymbolFact> chain = chain(symbol);
            int outermost = -1;
            for (int i = 0; i < chain.size(); i++) {
                if (anonymous(chain.get(i))) {
                    outermost = i;
                }
            }
            return outermost + 1 < chain.size() ? Optional.of(chain.get(outermost + 1)) : Optional.empty();
        }

        /**
         * Lines of the symbols nested in {@code symbol} that belong to another named owner. Found for every symbol of
         * the file at once, in one walk of each symbol's enclosing chain.
         */
        List<LineRange> nestedMembers(SymbolFact symbol) {
            if (nested.isEmpty()) {
                Map<SymbolId, List<LineRange>> byAncestor = new HashMap<>();
                for (SymbolFact s : symbols) {
                    List<SymbolFact> chain = chain(s);
                    Optional<SymbolId> owner = owner(s).map(SymbolFact::id);
                    for (int i = 1; i < chain.size(); i++) {
                        SymbolId ancestor = chain.get(i).id();
                        if (!owner.equals(Optional.of(ancestor)) && !ancestor.equals(s.id())) {
                            byAncestor
                                    .computeIfAbsent(ancestor, k -> new ArrayList<>())
                                    .add(s.location().lines());
                        }
                    }
                }
                nested = Optional.of(byAncestor);
            }
            return nested.get().getOrDefault(symbol.id(), List.of());
        }

        /** Whether a sibling declaration (one with the same enclosing symbol) overlaps this one's lines. */
        boolean sharesLines(SymbolFact symbol) {
            if (shared.isEmpty()) {
                shared = Optional.of(sharedIds());
            }
            return shared.get().contains(symbol.id());
        }

        /** Siblings sorted by first line, swept once: each overlaps an earlier one when it starts before their end. */
        private Set<SymbolId> sharedIds() {
            Map<Optional<SymbolId>, List<SymbolFact>> siblings = new HashMap<>();
            for (SymbolFact s : symbols) {
                siblings.computeIfAbsent(s.enclosing(), k -> new ArrayList<>()).add(s);
            }
            Set<SymbolId> out = new HashSet<>();
            for (List<SymbolFact> group : siblings.values()) {
                group.sort(Comparator.comparingInt(s -> s.location().lines().start()));
                SymbolFact reaching = group.getFirst();
                for (int i = 1; i < group.size(); i++) {
                    SymbolFact s = group.get(i);
                    if (s.location().lines().start()
                            <= reaching.location().lines().end()) {
                        out.add(s.id());
                        out.add(reaching.id());
                    }
                    if (s.location().lines().end() > reaching.location().lines().end()) {
                        reaching = s;
                    }
                }
            }
            return out;
        }

        private int depth(SymbolFact symbol) {
            return depths.computeIfAbsent(symbol.id(), id -> chain(symbol).size());
        }

        /** The symbol, then its enclosing symbols in this file, innermost first. */
        private List<SymbolFact> chain(SymbolFact symbol) {
            List<SymbolFact> chain = new ArrayList<>();
            Optional<SymbolFact> current = Optional.of(symbol);
            while (current.isPresent() && chain.size() <= symbols.size()) {
                SymbolFact s = current.get();
                chain.add(s);
                current = s.enclosing().map(byId::get);
            }
            return chain;
        }
    }
}
