package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * {@link GitObjects}, {@link DiffSource} and {@link LineMapper} over a {@link RepoSpec}, with no git.
 * Renames are detected by line similarity of at least 50%, which approximates git's default.
 */
public final class InMemoryGit implements GitObjects, DiffSource, LineMapper {
    private static final int RENAME_THRESHOLD = 50;

    private record Commit(CommitSha sha, List<CommitSha> parents, Map<String, String> tree) {}

    private final Map<CommitSha, Commit> commits = new LinkedHashMap<>();
    private final Map<String, CommitSha> names = new LinkedHashMap<>();
    private final Map<String, CommitSha> refs = new LinkedHashMap<>();

    private InMemoryGit() {}

    public static InMemoryGit of(RepoSpec spec) {
        InMemoryGit git = new InMemoryGit();
        for (RepoSpec.CommitSpec c : spec.commits()) {
            List<CommitSha> parents = c.parents().stream().map(git::sha).toList();
            CommitSha sha = hash(c.name(), parents, c.tree());
            git.commits.put(sha, new Commit(sha, parents, new TreeMap<>(c.tree())));
            git.names.put(c.name(), sha);
        }
        spec.refs().forEach((ref, name) -> git.refs.put(ref, git.sha(name)));
        return git;
    }

    /** The sha given to a named commit of the spec. */
    public CommitSha sha(String name) {
        CommitSha sha = names.get(name);
        if (sha == null) {
            throw new IllegalArgumentException("unknown commit " + name);
        }
        return sha;
    }

    public Map<String, CommitSha> shas() {
        return Map.copyOf(names);
    }

    private static CommitSha hash(String name, List<CommitSha> parents, Map<String, String> tree) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(name.getBytes(StandardCharsets.UTF_8));
            parents.forEach(p -> md.update(p.hex().getBytes(StandardCharsets.UTF_8)));
            new TreeMap<>(tree).forEach((k, v) -> {
                md.update(k.getBytes(StandardCharsets.UTF_8));
                md.update(v.getBytes(StandardCharsets.UTF_8));
            });
            return CommitSha.of(HexFormat.of().formatHex(md.digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Commit commit(CommitSha sha) {
        Commit c = commits.get(sha);
        if (c == null) {
            throw new IllegalArgumentException("unknown commit " + sha);
        }
        return c;
    }

    @Override
    public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
        return Optional.ofNullable(commits.get(commit))
                .map(c -> c.tree().get(path.value()))
                .map(s -> s.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Optional<CommitSha> resolve(String ref) {
        if (refs.containsKey(ref)) {
            return Optional.of(refs.get(ref));
        }
        if (ref.matches("[0-9a-f]{40}") && commits.containsKey(CommitSha.of(ref))) {
            return Optional.of(CommitSha.of(ref));
        }
        return Optional.empty();
    }

    @Override
    public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
        Set<CommitSha> ofA = ancestors(a);
        // breadth first from b finds the nearest common ancestor
        ArrayDeque<CommitSha> queue = new ArrayDeque<>(List.of(b));
        Set<CommitSha> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            CommitSha c = queue.removeFirst();
            if (!seen.add(c)) {
                continue;
            }
            if (ofA.contains(c)) {
                return Optional.of(c);
            }
            queue.addAll(commit(c).parents());
        }
        return Optional.empty();
    }

    private Set<CommitSha> ancestors(CommitSha start) {
        Set<CommitSha> seen = new HashSet<>();
        ArrayDeque<CommitSha> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            CommitSha c = queue.removeFirst();
            if (seen.add(c)) {
                queue.addAll(commit(c).parents());
            }
        }
        return seen;
    }

    @Override
    public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
        return ancestors(descendant).contains(ancestor);
    }

    @Override
    public List<RepoPath> files(CommitSha commit, String glob) {
        Pattern p = globToRegex(glob);
        return commit(commit).tree().keySet().stream()
                .filter(path -> p.matcher(path).matches())
                .sorted()
                .map(RepoPath::of)
                .toList();
    }

    /** Git pathspec glob: {@code **}{@code /} matches zero or more directories, {@code *} stays within one. */
    static Pattern globToRegex(String glob) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (glob.startsWith("**/", i)) {
                re.append("(?:.*/)?");
                i += 2;
            } else if (glob.startsWith("**", i)) {
                re.append(".*");
                i += 1;
            } else if (c == '*') {
                re.append("[^/]*");
            } else if (c == '?') {
                re.append("[^/]");
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(re.toString());
    }

    @Override
    public PrDiff diff(CommitSha base, CommitSha head) {
        CommitSha mb = mergeBase(base, head)
                .orElseThrow(() -> new IllegalArgumentException("no common history: " + base + " " + head));
        return new PrDiff(mb, head, diffTrees(commit(mb).tree(), commit(head).tree()));
    }

    private static List<FileDiff> diffTrees(Map<String, String> a, Map<String, String> b) {
        List<FileDiff> out = new ArrayList<>();
        Set<String> deleted = new TreeSet<>();
        Set<String> added = new TreeSet<>();
        for (String path : a.keySet()) {
            if (!b.containsKey(path)) {
                deleted.add(path);
            } else if (!a.get(path).equals(b.get(path))) {
                out.add(fileDiff(ChangeType.MODIFIED, path, a.get(path), path, b.get(path), 0));
            }
        }
        for (String path : b.keySet()) {
            if (!a.containsKey(path)) {
                added.add(path);
            }
        }
        for (String from : List.copyOf(deleted)) {
            String best = null;
            int bestScore = -1;
            for (String to : added) {
                int score = similarity(a.get(from), b.get(to));
                if (score > bestScore) {
                    best = to;
                    bestScore = score;
                }
            }
            if (best != null && bestScore >= RENAME_THRESHOLD) {
                out.add(fileDiff(ChangeType.RENAMED, from, a.get(from), best, b.get(best), bestScore));
                deleted.remove(from);
                added.remove(best);
            }
        }
        deleted.forEach(p -> out.add(fileDiff(ChangeType.DELETED, p, a.get(p), null, "", 0)));
        added.forEach(p -> out.add(fileDiff(ChangeType.ADDED, null, "", p, b.get(p), 0)));
        out.sort(Comparator.comparing(FileDiff::path));
        return out;
    }

    private static int similarity(String x, String y) {
        if (x.equals(y)) {
            return 100;
        }
        if (isBinary(x) || isBinary(y)) {
            return 0;
        }
        var lx = LineDiff.Lines.of(x).lines();
        var ly = LineDiff.Lines.of(y).lines();
        int total = lx.size() + ly.size();
        return total == 0 ? 100 : 200 * LineDiff.commonLines(lx, ly) / total;
    }

    private static boolean isBinary(String s) {
        return s.indexOf('\0') >= 0;
    }

    private static FileDiff fileDiff(
            ChangeType type, String basePath, String base, String headPath, String head, int similarity) {
        boolean binary = isBinary(base) || isBinary(head);
        return new FileDiff(
                type,
                Optional.ofNullable(basePath).map(RepoPath::of),
                Optional.ofNullable(headPath).map(RepoPath::of),
                similarity,
                binary,
                binary ? List.of() : LineDiff.hunks(base, head, 3));
    }

    @Override
    public Optional<MappedRange> map(RepoPath path, LineRange lines, CommitSha from, CommitSha to) {
        Map<String, String> a = commit(from).tree();
        Map<String, String> b = commit(to).tree();
        String content = a.get(path.value());
        if (content == null) {
            return Optional.empty();
        }
        String target = b.containsKey(path.value()) ? path.value() : null;
        if (target == null) {
            target = diffTrees(a, b).stream()
                    .filter(f ->
                            f.change() == ChangeType.RENAMED && f.basePath().equals(Optional.of(path)))
                    .map(f -> f.headPath().orElseThrow().value())
                    .findFirst()
                    .orElse(null);
        }
        if (target == null) {
            return Optional.empty();
        }
        var al = LineDiff.Lines.of(content).lines();
        var bl = LineDiff.Lines.of(b.get(target)).lines();
        if (lines.end() > al.size()) {
            return Optional.empty();
        }
        int[] kept = LineDiff.keptLines(al, bl);
        int first = kept[lines.start() - 1];
        for (int line = lines.start(); line <= lines.end(); line++) {
            int k = kept[line - 1];
            if (k < 0 || k != first + (line - lines.start())) {
                return Optional.empty();
            }
        }
        return Optional.of(new MappedRange(RepoPath.of(target), LineRange.of(first + 1, first + lines.length())));
    }
}
