package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.changes.Layer;
import dev.joao.skeptic.analyse.changes.LayerRules;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.TestAnnotations;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Builds a {@link ChangeSet} from a diff, the index at both sides and the merge-base's tree. */
public final class ChangeComputation {
    private static final String CLAUDE_MD = "CLAUDE.md";

    private ChangeComputation() {}

    /** The change set of the diff. {@code facts} is read as one snapshot by the caller. */
    public static ChangeSet compute(PrDiff diff, CodeFacts facts, GitObjects git, LayerRules rules) {
        CommitSha base = diff.mergeBase();
        CommitSha head = diff.head();
        Optional<IndexStatus> baseStatus = facts.status(base);
        Optional<IndexStatus> headStatus = facts.status(head);
        IndexAvailability baseIndex = IndexAvailability.of(baseStatus);
        IndexAvailability headIndex = IndexAvailability.of(headStatus);
        boolean ready = baseIndex == IndexAvailability.READY && headIndex == IndexAvailability.READY;
        int baseSkipped = ready ? baseStatus.map(IndexStatus::skippedUnits).orElse(0) : 0;
        int headSkipped = ready ? headStatus.map(IndexStatus::skippedUnits).orElse(0) : 0;
        SideFacts baseSide = new SideFacts(facts, git, base);
        SideFacts headSide = new SideFacts(facts, git, head);
        List<RepoPath> claudeMd = git.files(base, "**/" + CLAUDE_MD).stream()
                .filter(p -> p.fileName().equals(CLAUDE_MD))
                .toList();

        Set<RepoPath> unknown = new HashSet<>();
        Map<RepoPath, Optional<Boolean>> holdsTests = new HashMap<>();
        for (FileDiff f : diff.files()) {
            if (!ready) {
                continue;
            }
            if (isJava(f)
                    && (mayBeSkipped(f.basePath(), baseSide, baseSkipped)
                            || mayBeSkipped(f.headPath(), headSide, headSkipped))) {
                unknown.add(f.path());
                continue;
            }
            f.basePath().ifPresent(p -> holdsTests.put(p, holdsTests(p, baseSide)));
            // The head decides for a path both sides have
            f.headPath().ifPresent(p -> holdsTests.put(p, holdsTests(p, headSide)));
        }
        List<ChangedFile> files = diff.files().stream()
                .sorted(Comparator.comparing(FileDiff::path))
                .map(f -> new ChangedFile(
                        f.path(),
                        f.basePath(),
                        f.change(),
                        rules.layer(f.path(), holdsTests.getOrDefault(f.path(), Optional.empty())),
                        (ready && !unknown.contains(f.path())) ? holdsSymbols(f, baseSide, headSide) : isJava(f),
                        ready && !unknown.contains(f.path()),
                        applicable(claudeMd, f.path()),
                        rules.skillReferences(f.path())))
                .toList();
        List<ChangedSymbol> symbols = ready
                ? SymbolChanges.of(
                        diff, baseSide, headSide, p -> layerOf(rules, holdsTests, p), p -> !unknown.contains(p))
                : List.of();
        return new ChangeSet(base, head, baseIndex, headIndex, baseSkipped, headSkipped, files, symbols);
    }

    private static Layer layerOf(LayerRules rules, Map<RepoPath, Optional<Boolean>> holdsTests, RepoPath path) {
        return rules.layer(path, holdsTests.getOrDefault(path, Optional.empty()));
    }

    /** A Java file present at a side whose index skipped files and lists none of its symbols. */
    private static boolean mayBeSkipped(Optional<RepoPath> path, SideFacts side, int skipped) {
        return skipped > 0 && path.filter(p -> side.file(p).isEmpty()).isPresent();
    }

    /** Whether a Java file the index holds declares a test method, absent when the index lists nothing in it. */
    private static Optional<Boolean> holdsTests(RepoPath path, SideFacts side) {
        if (!path.isJava()) {
            return Optional.empty();
        }
        SideFacts.FileSymbols symbols = side.file(path);
        if (symbols.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(symbols.all().stream().anyMatch(TestAnnotations::isTestMethod));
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
