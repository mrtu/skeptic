package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.changes.LayerRules;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Builds a {@link ChangeSet} from a diff, the index at both sides and the merge-base's tree. */
public final class ChangeComputation {
    private static final String CLAUDE_MD = "CLAUDE.md";

    private ChangeComputation() {}

    /** The change set of the diff. {@code facts} is read as one snapshot by the caller. */
    public static ChangeSet compute(PrDiff diff, CodeFacts facts, GitObjects git, LayerRules rules) {
        CommitSha base = diff.mergeBase();
        CommitSha head = diff.head();
        IndexAvailability baseIndex = IndexAvailability.of(facts.status(base));
        IndexAvailability headIndex = IndexAvailability.of(facts.status(head));
        boolean ready = baseIndex == IndexAvailability.READY && headIndex == IndexAvailability.READY;
        SideFacts baseSide = new SideFacts(facts, git, base);
        SideFacts headSide = new SideFacts(facts, git, head);
        List<RepoPath> claudeMd = git.files(base, "**/" + CLAUDE_MD).stream()
                .filter(p -> p.fileName().equals(CLAUDE_MD))
                .toList();
        List<ChangedFile> files = diff.files().stream()
                .sorted(Comparator.comparing(FileDiff::path))
                .map(f -> new ChangedFile(
                        f.path(),
                        f.basePath(),
                        f.change(),
                        rules.layer(f.path()),
                        ready ? holdsSymbols(f, baseSide, headSide) : isJava(f),
                        applicable(claudeMd, f.path()),
                        rules.skillReferences(f.path())))
                .toList();
        List<ChangedSymbol> symbols = ready ? SymbolChanges.of(diff, baseSide, headSide, rules) : List.of();
        return new ChangeSet(base, head, baseIndex, headIndex, files, symbols);
    }

    private static boolean isJava(FileDiff file) {
        return file.basePath().filter(RepoPath::isJava).isPresent()
                || file.headPath().filter(RepoPath::isJava).isPresent();
    }

    private static boolean holdsSymbols(FileDiff file, SideFacts base, SideFacts head) {
        return isJava(file) && (has(file.basePath(), base) || has(file.headPath(), head));
    }

    private static boolean has(Optional<RepoPath> path, SideFacts side) {
        return path.filter(p -> !side.file(p).isEmpty()).isPresent();
    }

    /** The {@code CLAUDE.md} files in the root and every directory above the path, root first. */
    static List<RepoPath> applicable(List<RepoPath> claudeMd, RepoPath path) {
        String file = path.value();
        return claudeMd.stream()
                .filter(c -> {
                    String dir = c.value().substring(0, c.value().length() - CLAUDE_MD.length());
                    return file.startsWith(dir);
                })
                .sorted(Comparator.comparingInt((RepoPath c) -> c.value().split("/").length)
                        .thenComparing(c -> c))
                .toList();
    }
}
