package dev.joao.skeptic.workflows.internal.since;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.workflows.since.SinceLastReview.ChangedFile;
import dev.joao.skeptic.workflows.since.SinceLastReview.Listed;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The files changed between a previous head and a newer one, by path.
 *
 * <ul>
 *   <li>When the previous head is an ancestor of the new one and the base did not move (commits pushed on top), the
 *       diff between them.
 *   <li>Otherwise (a rebase, a force-push, or the base branch merged into the PR, UX2-1), an interdiff, so the base
 *       branch's own changes are never listed as the PR's: the PR's change at the previous head (from its base) is
 *       compared with its change at the new head (from its merge-base), file by file. A file whose change is the same
 *       is not listed, so a pure rebase lists nothing however far the base moved. A listed file counts the lines its
 *       change gained as additions and the lines it lost as deletions.
 * </ul>
 */
public final class Interdiff {

    /**
     * What was read.
     *
     * @param files sorted by path, at most the limit
     * @param listed whether they are all, cut at the limit, or nothing because git could not diff the heads
     */
    public record Files(List<ChangedFile> files, Listed listed) {
        public Files {
            files = List.copyOf(files);
        }
    }

    private static final System.Logger log = System.getLogger(Interdiff.class.getName());

    private final DiffSource diffs;
    private final GitObjects git;

    public Interdiff(DiffSource diffs, GitObjects git) {
        this.diffs = diffs;
        this.git = git;
    }

    /**
     * The files changed between {@code from} and {@code to}, sorted by path, at most {@code limit}.
     *
     * @param fromBase the previous review's base. Without one, the new merge-base stands in: the diff source starts
     *     from the merge-base of the two, which is the old base when the base branch only moved on
     */
    public Files between(CommitSha from, Optional<CommitSha> fromBase, CommitSha to, CommitSha toBase, int limit) {
        List<ChangedFile> files;
        try {
            files = fromBase.isPresent() && fromBase.get().equals(toBase) && git.isAncestor(from, to)
                    ? diffs.diff(from, to).files().stream()
                            .map(Interdiff::counted)
                            .toList()
                    : interdiff(
                            diffs.diff(fromBase.orElse(toBase), from).files(),
                            diffs.diff(toBase, to).files(),
                            from,
                            to);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not diff " + from.hex() + " and " + to.hex(), e);
            return new Files(List.of(), Listed.UNREAD);
        }
        List<ChangedFile> sorted =
                files.stream().sorted(Comparator.comparing(ChangedFile::path)).toList();
        return sorted.size() > limit
                ? new Files(sorted.subList(0, limit), Listed.CUT)
                : new Files(sorted, Listed.COMPLETE);
    }

    private static ChangedFile counted(FileDiff file) {
        return new ChangedFile(file.path(), file.change(), file.additions(), file.deletions());
    }

    private List<ChangedFile> interdiff(List<FileDiff> before, List<FileDiff> after, CommitSha from, CommitSha to) {
        Map<RepoPath, FileDiff> old = byPath(before);
        Map<RepoPath, FileDiff> now = byPath(after);
        TreeSet<RepoPath> paths = new TreeSet<>(old.keySet());
        paths.addAll(now.keySet());
        List<ChangedFile> out = new ArrayList<>();
        for (RepoPath path : paths) {
            Optional<FileDiff> o = Optional.ofNullable(old.get(path));
            Optional<FileDiff> n = Optional.ofNullable(now.get(path));
            if (o.isPresent() && n.isPresent() && sameChange(o.get(), n.get(), from, to)) {
                continue;
            }
            List<String> oldAdded = lines(o, DiffLine.Kind.ADDED);
            List<String> newAdded = lines(n, DiffLine.Kind.ADDED);
            List<String> oldRemoved = lines(o, DiffLine.Kind.REMOVED);
            List<String> newRemoved = lines(n, DiffLine.Kind.REMOVED);
            int gained = minus(newAdded, oldAdded) + minus(oldRemoved, newRemoved);
            int lost = minus(oldAdded, newAdded) + minus(newRemoved, oldRemoved);
            out.add(new ChangedFile(path, change(o, n), gained, lost));
        }
        return out;
    }

    /**
     * The change type of a path between the two heads: in both PR diffs it was modified, only in the new one it is the
     * new change, and only in the old one the PR no longer changes it, so a file it had added is gone and one it had
     * deleted is back.
     */
    private static ChangeType change(Optional<FileDiff> old, Optional<FileDiff> now) {
        if (now.isPresent()) {
            return old.isPresent() ? ChangeType.MODIFIED : now.get().change();
        }
        return switch (old.orElseThrow().change()) {
            case ADDED, COPIED -> ChangeType.DELETED;
            case DELETED -> ChangeType.ADDED;
            case MODIFIED, RENAMED -> ChangeType.MODIFIED;
        };
    }

    /**
     * Whether the PR changes a file the same way at both heads: the same kind, paths, modes and added and removed
     * lines. Binary files have no lines, so their bytes at the two heads are compared.
     */
    private boolean sameChange(FileDiff old, FileDiff now, CommitSha from, CommitSha to) {
        if (old.change() != now.change()
                || !old.basePath().equals(now.basePath())
                || !old.headPath().equals(now.headPath())
                || !old.baseMode().equals(now.baseMode())
                || !old.headMode().equals(now.headMode())
                || old.binary() != now.binary()) {
            return false;
        }
        if (old.binary()) {
            Optional<RepoPath> path = now.headPath();
            return path.isEmpty() || sameBytes(path.get(), from, to);
        }
        return changed(old).equals(changed(now));
    }

    /** The most bytes of a binary file compared. A bigger one counts as changed when its size differs. */
    static final long BINARY_COMPARE_LIMIT = 1024 * 1024;

    private boolean sameBytes(RepoPath path, CommitSha from, CommitSha to) {
        var before = git.blobSize(from, path);
        var after = git.blobSize(to, path);
        if (before.isEmpty() || after.isEmpty() || before.getAsLong() != after.getAsLong()) {
            return before.equals(after);
        }
        if (before.getAsLong() > BINARY_COMPARE_LIMIT) {
            return true;
        }
        return Arrays.equals(
                git.blob(from, path).orElse(new byte[0]), git.blob(to, path).orElse(new byte[0]));
    }

    /** The added and removed lines of a change, in order, without their line numbers or context. */
    private static List<String> changed(FileDiff file) {
        return file.hunks().stream()
                .flatMap(h -> h.lines().stream())
                .filter(l -> l.kind() != DiffLine.Kind.CONTEXT)
                .map(l -> l.kind() + (l.noNewlineAtEnd() ? "\\" : ":") + l.text())
                .toList();
    }

    private static List<String> lines(Optional<FileDiff> file, DiffLine.Kind kind) {
        return file.map(f -> f.hunks().stream()
                        .flatMap(h -> h.lines().stream())
                        .filter(l -> l.kind() == kind)
                        .map(DiffLine::text)
                        .toList())
                .orElse(List.of());
    }

    /** How many of {@code a} are left once each line of {@code b} cancels one equal line of {@code a}. */
    private static int minus(List<String> a, List<String> b) {
        Map<String, Integer> counts = new HashMap<>();
        a.forEach(l -> counts.merge(l, 1, Integer::sum));
        b.forEach(l -> counts.merge(l, -1, Integer::sum));
        return counts.values().stream().mapToInt(v -> Math.max(0, v)).sum();
    }

    private static Map<RepoPath, FileDiff> byPath(List<FileDiff> files) {
        Map<RepoPath, FileDiff> map = new TreeMap<>();
        files.forEach(f -> map.putIfAbsent(f.path(), f));
        return map;
    }
}
