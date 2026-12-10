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
    /** The peel suffix {@link #resolve} takes, as {@code git rev-parse} does. */
    private static final String COMMIT_SUFFIX = "^{commit}";

    private static final int RENAME_THRESHOLD = 50;

    private record Commit(
            CommitSha sha, List<CommitSha> parents, Map<String, String> tree, Map<String, String> modes) {}

    private final Map<CommitSha, Commit> commits = new LinkedHashMap<>();
    private final Map<String, CommitSha> names = new LinkedHashMap<>();
    private final Map<String, CommitSha> refs = new LinkedHashMap<>();

    private InMemoryGit() {}

    public static InMemoryGit of(RepoSpec spec) {
        InMemoryGit git = new InMemoryGit();
        for (RepoSpec.CommitSpec c : spec.commits()) {
            List<CommitSha> parents = c.parents().stream().map(git::sha).toList();
            CommitSha sha = hash(c.name(), parents, c.tree());
            Map<String, String> modes = new TreeMap<>(c.modes());
            // Fill in default mode for files not explicitly specified
            c.tree().keySet().forEach(path -> modes.putIfAbsent(path, "100644"));
            git.commits.put(sha, new Commit(sha, parents, new TreeMap<>(c.tree()), modes));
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
    public java.util.OptionalLong blobSize(CommitSha commit, RepoPath path) {
        return blob(commit, path).map(b -> java.util.OptionalLong.of(b.length)).orElse(java.util.OptionalLong.empty());
    }

    /**
     * A ref name or a full commit id. {@code <rev>^{commit}} resolves as {@code <rev>}, as {@code git rev-parse} peels
     * it: every object this fake addresses by id is a commit.
     */
    @Override
    public Optional<CommitSha> resolve(String ref) {
        if (ref.startsWith("-")) {
            throw new IllegalArgumentException("ref must not start with -: " + ref);
        }
        if (ref.endsWith(COMMIT_SUFFIX) && ref.length() > COMMIT_SUFFIX.length()) {
            return resolve(ref.substring(0, ref.length() - COMMIT_SUFFIX.length()));
        }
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
    public Optional<List<dev.joao.skeptic.core.git.TreeEntry>> tree(CommitSha commit) {
        return list(commit, "");
    }

    @Override
    public Optional<List<dev.joao.skeptic.core.git.TreeEntry>> tree(CommitSha commit, RepoPath dir) {
        return list(commit, dir.value() + "/");
    }

    /**
     * One level below {@code prefix} ({@code ""} for the root, else a directory and a slash). A directory exists only
     * when a file lies under it, as in git, so a prefix nothing starts with is no directory.
     */
    private Optional<List<dev.joao.skeptic.core.git.TreeEntry>> list(CommitSha sha, String prefix) {
        Commit c = commits.get(sha);
        if (c == null) {
            return Optional.empty();
        }
        Map<String, dev.joao.skeptic.core.git.TreeEntry.Kind> children = new TreeMap<>();
        for (String path : c.tree().keySet()) {
            if (!path.startsWith(prefix)) {
                continue;
            }
            String rest = path.substring(prefix.length());
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                children.put(rest.substring(0, slash), dev.joao.skeptic.core.git.TreeEntry.Kind.DIR);
            } else {
                children.put(rest, kind(c.modes().getOrDefault(path, "100644")));
            }
        }
        if (children.isEmpty() && !prefix.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(children.entrySet().stream()
                .map(e -> new dev.joao.skeptic.core.git.TreeEntry(
                        e.getKey(), RepoPath.of(prefix + e.getKey()), e.getValue()))
                .toList());
    }

    private static dev.joao.skeptic.core.git.TreeEntry.Kind kind(String mode) {
        return switch (mode) {
            case "120000" -> dev.joao.skeptic.core.git.TreeEntry.Kind.LINK;
            case "160000" -> dev.joao.skeptic.core.git.TreeEntry.Kind.SUBMODULE;
            default -> dev.joao.skeptic.core.git.TreeEntry.Kind.FILE;
        };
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

    @Override
    public List<dev.joao.skeptic.core.git.GrepMatch> grep(
            CommitSha commit, String pattern, String pathGlob, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        Pattern p;
        try {
            p = Pattern.compile(pattern);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new dev.joao.skeptic.core.git.GrepFailedException(
                    dev.joao.skeptic.core.git.GrepFailedException.Reason.INVALID_PATTERN,
                    e.getDescription(),
                    "bad pattern");
        }
        Pattern pg = globToRegex(pathGlob);
        Commit c = commits.get(commit);
        if (c == null) {
            throw new dev.joao.skeptic.core.git.GrepFailedException(
                    dev.joao.skeptic.core.git.GrepFailedException.Reason.FAILED, "", "unknown commit " + commit);
        }
        return c.tree().entrySet().stream()
                .filter(e -> pg.matcher(e.getKey()).matches())
                // git grep -I skips binary files
                .filter(e -> !isBinary(e.getValue()))
                .flatMap(e -> {
                    String[] lines = e.getValue().split("\n", -1);
                    List<dev.joao.skeptic.core.git.GrepMatch> matches = new ArrayList<>();
                    for (int i = 0; i < lines.length; i++) {
                        if (p.matcher(lines[i]).find()) {
                            matches.add(new dev.joao.skeptic.core.git.GrepMatch(
                                    RepoPath.of(e.getKey()), i + 1, grepText(lines[i])));
                        }
                    }
                    return matches.stream();
                })
                .limit(limit)
                .toList();
    }

    /** The first {@code MAX_TEXT_BYTES} bytes of a line, without a character cut in two, as the real grep does. */
    private static String grepText(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        int max = dev.joao.skeptic.core.git.GrepMatch.MAX_TEXT_BYTES;
        if (bytes.length <= max) {
            return line;
        }
        // back off to the start of the character the limit falls in
        int end = max;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    @Override
    public List<dev.joao.skeptic.core.git.LogEntry> log(CommitSha commit, RepoPath path, int limit) {
        List<dev.joao.skeptic.core.git.LogEntry> result = new ArrayList<>();
        Set<CommitSha> seen = new HashSet<>();
        ArrayDeque<CommitSha> queue = new ArrayDeque<>(List.of(commit));

        while (!queue.isEmpty() && result.size() < limit) {
            CommitSha c = queue.removeFirst();
            if (!seen.add(c)) {
                continue;
            }
            Commit cm = commit(c);
            // Check if this commit touches the path
            if (cm.tree().containsKey(path.value())) {
                result.add(new dev.joao.skeptic.core.git.LogEntry(
                        c,
                        "author",
                        java.time.Instant.EPOCH,
                        "commit " + c.hex().substring(0, 7)));
            }
            queue.addAll(cm.parents());
        }
        return result;
    }

    @Override
    public List<dev.joao.skeptic.core.git.BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
        // Simple implementation: attribute all lines to the given commit
        return List.of(new dev.joao.skeptic.core.git.BlameLine(commit, "author", lines));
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
        return new PrDiff(mb, head, diffTrees(commit(mb), commit(head)));
    }

    private List<FileDiff> diffTrees(Commit a, Commit b) {
        List<FileDiff> out = new ArrayList<>();
        Set<String> deleted = new TreeSet<>();
        Set<String> added = new TreeSet<>();
        for (String path : a.tree().keySet()) {
            if (!b.tree().containsKey(path)) {
                deleted.add(path);
            } else {
                String aContent = a.tree().get(path);
                String bContent = b.tree().get(path);
                String aMode = a.modes().getOrDefault(path, "100644");
                String bMode = b.modes().getOrDefault(path, "100644");
                // Modified if content changed OR mode changed
                if (!aContent.equals(bContent) || !aMode.equals(bMode)) {
                    out.add(fileDiff(ChangeType.MODIFIED, path, aContent, path, bContent, 0, a, b));
                }
            }
        }
        for (String path : b.tree().keySet()) {
            if (!a.tree().containsKey(path)) {
                added.add(path);
            }
        }
        for (String from : List.copyOf(deleted)) {
            String best = null;
            int bestScore = -1;
            for (String to : added) {
                int score = similarity(a.tree().get(from), b.tree().get(to));
                if (score > bestScore) {
                    best = to;
                    bestScore = score;
                }
            }
            if (best != null && bestScore >= RENAME_THRESHOLD) {
                out.add(fileDiff(
                        ChangeType.RENAMED,
                        from,
                        a.tree().get(from),
                        best,
                        b.tree().get(best),
                        bestScore,
                        a,
                        b));
                deleted.remove(from);
                added.remove(best);
            }
        }
        deleted.forEach(p -> out.add(fileDiff(ChangeType.DELETED, p, a.tree().get(p), null, "", 0, a, b)));
        added.forEach(
                p -> out.add(fileDiff(ChangeType.ADDED, null, "", p, b.tree().get(p), 0, a, b)));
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

    private FileDiff fileDiff(
            ChangeType type,
            String basePath,
            String base,
            String headPath,
            String head,
            int similarity,
            Commit baseCommit,
            Commit headCommit) {
        boolean binary = isBinary(base) || isBinary(head);
        Optional<String> baseMode = basePath == null
                ? Optional.empty()
                : Optional.ofNullable(baseCommit.modes().get(basePath)).or(() -> Optional.of("100644"));
        Optional<String> headMode = headPath == null
                ? Optional.empty()
                : Optional.ofNullable(headCommit.modes().get(headPath)).or(() -> Optional.of("100644"));
        // Binary files have no hunks. Deleted files keep their removed lines, as git prints them
        boolean noHunks = binary;
        return new FileDiff(
                type,
                Optional.ofNullable(basePath).map(RepoPath::of),
                Optional.ofNullable(headPath).map(RepoPath::of),
                baseMode,
                headMode,
                similarity,
                binary,
                noHunks ? List.of() : LineDiff.hunks(base, head, 3));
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
            target = diffTrees(commit(from), commit(to)).stream()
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
