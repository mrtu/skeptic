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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/** The symbols and source of one side of the diff, read once per file. */
final class SideFacts {
    /** Larger files are not read, so their declarations are compared by the index's facts alone. */
    static final long MAX_SOURCE_BYTES = 4L * 1024 * 1024;

    private final CodeFacts facts;
    private final GitObjects git;
    private final CommitSha commit;
    private final Map<RepoPath, FileSymbols> files = new HashMap<>();
    private final Map<RepoPath, Optional<String[]>> sources = new HashMap<>();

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
        RepoPath path = symbol.location().path();
        Optional<String[]> source = sources.computeIfAbsent(path, this::read);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        String[] lines = source.get();
        List<LineRange> nested = file(path).nestedMembers(symbol);
        StringBuilder own = new StringBuilder();
        LineRange range = symbol.location().lines();
        for (int line = range.start(); line <= Math.min(range.end(), lines.length); line++) {
            int l = line;
            if (nested.stream().noneMatch(r -> r.contains(l))) {
                own.append(lines[line - 1]).append('\n');
            }
        }
        return Optional.of(Declarations.of(symbol, own.toString()));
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
        private final List<SymbolFact> symbols;
        private final Map<SymbolId, SymbolFact> byId = new LinkedHashMap<>();

        FileSymbols(List<SymbolFact> symbols) {
            this.symbols = List.copyOf(symbols);
            symbols.forEach(s -> byId.put(s.id(), s));
        }

        boolean isEmpty() {
            return symbols.isEmpty();
        }

        /** The types declared at the top of the file. */
        List<SymbolFact> topLevel() {
            return symbols.stream().filter(s -> s.enclosing().isEmpty()).toList();
        }

        /**
         * The named symbol a line belongs to: the innermost declaration around it, rolled up out of any lambda or
         * anonymous class to the nearest named member, as the graph diff does.
         */
        Optional<SymbolFact> ownerAt(int line) {
            return symbols.stream()
                    .filter(s -> s.location().lines().contains(line))
                    .min(Comparator.<SymbolFact>comparingInt(
                                    s -> s.location().lines().length())
                            .thenComparing(Comparator.<SymbolFact>comparingInt(s -> depth(s))
                                    .reversed()))
                    .flatMap(this::owner);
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

        /** Lines of the symbols nested in {@code symbol} that belong to another named owner. */
        List<LineRange> nestedMembers(SymbolFact symbol) {
            List<LineRange> out = new ArrayList<>();
            for (SymbolFact s : symbols) {
                if (!s.id().equals(symbol.id())
                        && chain(s).stream().anyMatch(a -> a.id().equals(symbol.id()))
                        && owner(s).filter(o -> o.id().equals(symbol.id())).isEmpty()) {
                    out.add(s.location().lines());
                }
            }
            return out;
        }

        private int depth(SymbolFact symbol) {
            return chain(symbol).size();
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
