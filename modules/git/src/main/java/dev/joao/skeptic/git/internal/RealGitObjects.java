package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepFailedException;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.git.TreeEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link GitObjects} implementation over a repository clone. Blobs come from one long-lived
 * {@code git cat-file --batch}, other reads run a git command each.
 */
public final class RealGitObjects implements GitObjects, AutoCloseable {
    private final ProcessRunner runner;
    private final Path repoPath;
    private static final Duration GREP_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration GRACE = Duration.ofSeconds(2);
    /** A path longer than this in grep output is not a path git would store, so the output is not trusted. */
    private static final int MAX_PATH_BYTES = 64 * 1024;
    /** One directory's {@code ls-tree} output: some 100,000 entries. A folder bigger than that is refused. */
    static final long MAX_TREE_BYTES = 16L * 1024 * 1024;

    private final CatFileBatch batch;
    private final CatFileBatch sizes;

    public RealGitObjects(ProcessRunner runner, Path repoPath) {
        this.runner = runner;
        this.repoPath = repoPath;
        this.batch = new CatFileBatch(runner, repoPath);
        this.sizes = CatFileBatch.check(runner, repoPath);
    }

    @Override
    public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
        String rev = commit.hex() + ":" + path.value();
        if (!fitsOneLine(rev)) {
            ProcessResult result = catFile("blob", rev);
            return result.succeeded() ? Optional.of(result.stdout()) : Optional.empty();
        }
        return batch.blob(rev);
    }

    /** From a long-lived {@code git cat-file --batch-check}, which reads object headers only. */
    @Override
    public OptionalLong blobSize(CommitSha commit, RepoPath path) {
        String rev = commit.hex() + ":" + path.value();
        if (!fitsOneLine(rev)) {
            ProcessResult type = catFile("-t", rev);
            if (!type.succeeded() || !type.stdoutText().strip().equals("blob")) {
                return OptionalLong.empty();
            }
            ProcessResult size = catFile("-s", rev);
            String digits = size.stdoutText().strip();
            return size.succeeded() && digits.matches("[0-9]{1,18}")
                    ? OptionalLong.of(Long.parseLong(digits))
                    : OptionalLong.empty();
        }
        return sizes.size(rev);
    }

    /**
     * Whether the batch protocol, one request per line, can carry {@code rev}. A path git stores may hold a newline
     * or a carriage return, which is a valid {@link RepoPath} (F7-2): such a name is read by a one-off
     * {@code git cat-file}, where it is one argument.
     */
    private static boolean fitsOneLine(String rev) {
        return rev.indexOf('\n') < 0 && rev.indexOf('\r') < 0;
    }

    /**
     * A one-off {@code git cat-file <option> <rev>}. A missing object exits non-zero. A result cut at the output cap
     * or by the timeout is a failure of git, not a missing file.
     */
    private ProcessResult catFile(String option, String rev) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "cat-file", option, rev)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());
        if (result.timedOut() || result.truncated()) {
            throw new InfrastructureException("git cat-file " + option + " did not finish in " + repoPath);
        }
        return result;
    }

    @Override
    public Optional<CommitSha> resolve(String ref) {
        if (ref.startsWith("-")) {
            throw new IllegalArgumentException("ref must not start with -: " + ref);
        }

        ProcessResult result = runner.run(ProcessSpec.of("git", "rev-parse", "--verify", ref)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(5))
                .build());

        if (!result.succeeded()) {
            return Optional.empty();
        }

        String sha = result.stdoutText().strip();
        if (sha.length() == 40 && sha.matches("[0-9a-f]{40}")) {
            return Optional.of(CommitSha.of(sha));
        }

        return Optional.empty();
    }

    @Override
    public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "merge-base", a.hex(), b.hex())
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(10))
                .build());

        if (!result.succeeded()) {
            return Optional.empty();
        }

        String sha = result.stdoutText().strip();
        return Optional.of(CommitSha.of(sha));
    }

    @Override
    public List<RepoPath> files(CommitSha commit, String glob) {
        validateGlob(glob);

        // git ls-tree uses shell glob syntax, not pathspec
        // Use git ls-files for better glob support via pathspec
        // -z: paths are NUL-terminated and never quoted, so non-ASCII and other special names come out as they are
        ProcessResult result = runner.run(ProcessSpec.of("git", "ls-tree", "-r", "-z", "--name-only", commit.hex())
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            return List.of();
        }

        // Filter in-process using the pathspec glob semantics
        Pattern pattern = globToPattern(glob);
        return Arrays.stream(result.stdoutText().split("\0"))
                .filter(line -> !line.isEmpty())
                .filter(line -> pattern.matcher(line).matches())
                .flatMap(line -> toRepoPath(line).stream())
                .sorted()
                .toList();
    }

    private static Pattern globToPattern(String glob) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (glob.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 2;
            } else if (glob.startsWith("**", i)) {
                regex.append(".*");
                i += 1;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else if ("[]{}()|+^$.\\".indexOf(c) >= 0) {
                regex.append('\\').append(c);
            } else {
                regex.append(c);
            }
        }
        regex.append("$");
        return Pattern.compile(regex.toString());
    }

    @Override
    public Optional<List<TreeEntry>> tree(CommitSha commit) {
        return listTree(commit.hex() + "^{tree}", "");
    }

    @Override
    public Optional<List<TreeEntry>> tree(CommitSha commit, RepoPath dir) {
        // <sha>:<path> looks the path up in the commit's tree, entry by entry: a link or a submodule on the way is not
        // a tree, so nothing outside the commit's own tree is reached. The path is one argument, never a pathspec,
        // and starts with the sha, so it is never read as an option. The path itself must name a tree: ls-tree peels
        // a submodule entry whose commit the clone has to that commit's root, which is no folder of this commit
        // (wave UXa review, UX3-5)
        String rev = commit.hex() + ":" + dir.value();
        ProcessResult type = catFile("-t", rev);
        if (!type.succeeded() || !type.stdoutText().strip().equals("tree")) {
            return Optional.empty();
        }
        Optional<List<TreeEntry>> listed = listTree(rev, dir.value() + "/");
        if (listed.isEmpty()) {
            // git said it is a tree and then could not list it: a broken clone, not a missing folder
            throw new InfrastructureException("git ls-tree could not list the tree " + rev + " in " + repoPath);
        }
        return listed;
    }

    /**
     * {@code git ls-tree -z <tree-ish>}: one level, records {@code <mode> <type> <oid>\t<name>\0}, names unquoted. A
     * tree-ish git cannot resolve to a tree (an unknown commit, a missing path, a file, a link, a submodule) exits
     * non-zero and is empty. Output past {@link #MAX_TREE_BYTES} or a timeout is a failure of git, not an empty
     * folder.
     */
    private Optional<List<TreeEntry>> listTree(String treeIsh, String prefix) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "ls-tree", "-z", treeIsh)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .maxOutputBytes(MAX_TREE_BYTES)
                .build());
        if (result.timedOut() || result.truncated()) {
            throw new InfrastructureException("git ls-tree did not finish within its limits in " + repoPath);
        }
        if (!result.succeeded()) {
            return Optional.empty();
        }
        List<TreeEntry> entries = new ArrayList<>();
        for (String record : result.stdoutText().split("\0", -1)) {
            if (record.isEmpty()) {
                continue;
            }
            parseTreeRecord(record, prefix).ifPresent(entries::add);
        }
        entries.sort(Comparator.comparing(TreeEntry::name));
        return Optional.of(List.copyOf(entries));
    }

    /** One {@code ls-tree} record, or empty for a name {@link RepoPath} cannot hold (git fsck would refuse it). */
    static Optional<TreeEntry> parseTreeRecord(String record, String prefix) {
        int tab = record.indexOf('\t');
        if (tab < 0) {
            throw new InfrastructureException("git ls-tree record without a name");
        }
        String[] header = record.substring(0, tab).split(" ", -1);
        String name = record.substring(tab + 1);
        if (header.length != 3 || name.isEmpty() || name.indexOf('/') >= 0) {
            throw new InfrastructureException("unexpected git ls-tree record");
        }
        TreeEntry.Kind kind = switch (header[1]) {
            case "tree" -> TreeEntry.Kind.DIR;
            case "commit" -> TreeEntry.Kind.SUBMODULE;
            case "blob" -> header[0].equals("120000") ? TreeEntry.Kind.LINK : TreeEntry.Kind.FILE;
            default -> throw new InfrastructureException("unexpected git ls-tree type " + header[1]);
        };
        return toRepoPath(prefix + name).map(path -> new TreeEntry(name, path, kind));
    }

    @Override
    public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
        ProcessResult result =
                runner.run(ProcessSpec.of("git", "merge-base", "--is-ancestor", ancestor.hex(), descendant.hex())
                        .in(repoPath)
                        .env(GitEnv.secure())
                        .cleanEnvironment()
                        .timeout(Duration.ofSeconds(10))
                        .build());

        return result.exitCode() == 0;
    }

    /**
     * Streams {@code git grep -z} and stops reading, and kills git, once it has {@code limit} matches. Records are
     * {@code <commit>:<path>\0<line>\0<text>\n}, with the path unquoted, so a colon or any other byte in it is
     * safe. {@code --max-count} stops git early within each file too. Exit 1 (no match) is an empty list. Any other
     * exit is a {@link GrepFailedException}, read from git's first stderr line: a pattern or pathspec git refuses
     * is {@code INVALID_PATTERN} or {@code INVALID_GLOB}, anything else {@code FAILED} (wave 3 review, F1-3). A
     * search that runs past its timeout is an {@link InfrastructureException}, since what it found so far may not
     * be the first matches.
     */
    @Override
    public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        validateGlob(pathGlob);

        List<String> cmd = List.of(
                "git",
                "grep",
                "-E", // extended regex
                "-n", // line numbers
                "-z", // NUL after the name and the line number, and no quoting
                "-I", // skip binary files
                "--no-color",
                "--max-count=" + limit,
                "-e", // the pattern is never read as an option, e.g. --open-files-in-pager=<cmd>
                pattern,
                commit.hex(),
                "--",
                pathGlob);
        RunningProcess process = runner.start(ProcessSpec.of(cmd)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .build());
        StderrHead stderr = StderrHead.start(process.stderr());
        AtomicBoolean timedOut = new AtomicBoolean();
        Thread watchdog = Thread.ofVirtual().start(() -> {
            try {
                if (process.waitFor(GREP_TIMEOUT).isEmpty()) {
                    timedOut.set(true);
                    process.terminate(GRACE);
                }
            } catch (InterruptedException e) {
                // the search finished first
            }
        });

        String prefix = commit.hex() + ":";
        List<GrepMatch> matches = new ArrayList<>();
        try (InputStream in = new BufferedInputStream(process.stdout())) {
            while (matches.size() < limit) {
                Optional<byte[]> name = readUntil(in, (byte) 0, MAX_PATH_BYTES);
                if (name.isEmpty()) {
                    break;
                }
                String qualified = new String(name.get(), StandardCharsets.UTF_8);
                int line = Integer.parseInt(new String(
                        readUntil(in, (byte) 0, 16).orElseThrow(() -> new IOException("grep output ends early")),
                        StandardCharsets.US_ASCII));
                String text = readText(in);
                if (!qualified.startsWith(prefix)) {
                    throw new IOException("grep output without the commit prefix");
                }
                toRepoPath(qualified.substring(prefix.length()))
                        .ifPresent(path -> matches.add(new GrepMatch(path, line, text)));
            }
            if (matches.size() >= limit) {
                // enough: stop git rather than read the rest of its output
                process.terminate(GRACE);
                return List.copyOf(matches);
            }
            int exit = process.waitFor();
            if (timedOut.get()) {
                throw new InfrastructureException("git grep timed out after " + GREP_TIMEOUT + " in " + repoPath);
            }
            if (exit == 0 || exit == 1) {
                // 1 is "no match", with nothing printed
                return List.copyOf(matches);
            }
            throw grepFailure(exit, pattern, stderr.text());
        } catch (IOException | NumberFormatException e) {
            if (timedOut.get()) {
                throw new InfrastructureException("git grep timed out after " + GREP_TIMEOUT + " in " + repoPath);
            }
            throw new InfrastructureException("cannot read git grep output in " + repoPath, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InfrastructureException("interrupted during git grep", e);
        } finally {
            watchdog.interrupt();
            if (process.isAlive()) {
                try {
                    process.terminate(GRACE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** A path git printed, or empty for one {@link RepoPath} cannot hold (a name git fsck would refuse). */
    private static Optional<RepoPath> toRepoPath(String path) {
        try {
            return Optional.of(RepoPath.of(path));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Bytes up to {@code end}, which is consumed. Empty at a clean end of stream. */
    private static Optional<byte[]> readUntil(InputStream in, byte end, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != end) {
            if (b < 0) {
                if (out.size() == 0) {
                    return Optional.empty();
                }
                throw new IOException("grep output ends inside a record");
            }
            if (out.size() >= max) {
                throw new IOException("grep record field longer than " + max + " bytes");
            }
            out.write(b);
        }
        return Optional.of(out.toByteArray());
    }

    /**
     * The rest of the line: its first {@link GrepMatch#MAX_TEXT_BYTES} bytes are kept and the rest is skipped
     * without being held. A character cut in two by the limit is dropped.
     */
    private static String readText(InputStream in) throws IOException {
        // one byte past the limit is kept, to see whether the limit falls inside a character
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != '\n' && b >= 0) {
            if (out.size() <= GrepMatch.MAX_TEXT_BYTES) {
                out.write(b);
            }
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length <= GrepMatch.MAX_TEXT_BYTES) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        // back off to the start of the character the limit falls in
        int end = GrepMatch.MAX_TEXT_BYTES;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    /** git's regex error: {@code fatal: -e option, '<pattern>': <reason>} (older gits say "command line"). */
    private static GrepFailedException grepFailure(int exit, String pattern, String stderr) {
        String first = stderr.lines().findFirst().orElse("");
        // git compiles each line of a multi-line pattern on its own and quotes only the line it refused (F7-1), so
        // the whole pattern and each of its lines are accepted, and nothing else
        List<String> quoted = new ArrayList<>();
        quoted.add(pattern);
        pattern.lines().forEach(quoted::add);
        for (String where : List.of("-e option, ", "command line, ")) {
            Optional<String> matched = quoted.stream()
                    .map(q -> "fatal: " + where + "'" + q + "': ")
                    .filter(stderr::startsWith)
                    .findFirst();
            if (matched.isPresent()) {
                String prefix = matched.get();
                String reason = stderr.substring(prefix.length())
                        .lines()
                        .findFirst()
                        .orElse("")
                        .strip();
                return new GrepFailedException(
                        GrepFailedException.Reason.INVALID_PATTERN,
                        reason.isEmpty() ? "invalid regular expression" : reason,
                        "git grep refused the pattern: " + reason);
            }
        }
        if (first.startsWith("fatal: Invalid pathspec") || first.startsWith("fatal: pathspec ")) {
            return new GrepFailedException(
                    GrepFailedException.Reason.INVALID_GLOB,
                    first.startsWith("fatal: Invalid pathspec magic") ? "invalid pathspec magic" : "invalid pathspec",
                    "git grep refused the path glob: " + first);
        }
        return new GrepFailedException(GrepFailedException.Reason.FAILED, "", "git grep exited " + exit + ": " + first);
    }

    /**
     * The first {@value #MAX_STDERR} bytes of a stream, read to its end on a platform thread of its own: a blocking read
     * on a virtual thread can pin its carrier (X-2, wave M3b review N20-7).
     */
    static final class StderrHead {
        private static final int MAX_STDERR = 16 * 1024;
        private final ByteArrayOutputStream head = new ByteArrayOutputStream();
        private final Thread reader;

        private StderrHead(InputStream stream) {
            this.reader = Thread.ofPlatform().name("git-stderr-", 0).daemon().unstarted(() -> {
                byte[] buffer = new byte[1024];
                try (stream) {
                    int n;
                    while ((n = stream.read(buffer)) >= 0) {
                        synchronized (head) {
                            head.write(buffer, 0, Math.max(0, Math.min(n, MAX_STDERR - head.size())));
                        }
                    }
                } catch (IOException ignored) {
                    // the process ended
                }
            });
        }

        static StderrHead start(InputStream stream) {
            StderrHead h = new StderrHead(stream);
            h.reader.start();
            return h;
        }

        /** The thread that reads the stream. */
        Thread reader() {
            return reader;
        }

        /** What was read once the process has exited. Waits a little for the reader to see the end. */
        String text() throws InterruptedException {
            reader.join(Duration.ofSeconds(5));
            synchronized (head) {
                return head.toString(StandardCharsets.UTF_8);
            }
        }
    }

    @Override
    public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("log");
        cmd.add("--max-count=" + limit);
        cmd.add("--format=%H%x00%an%x00%at%x00%s");
        cmd.add(commit.hex());
        cmd.add("--");
        cmd.add(path.value());

        ProcessResult result = runner.run(ProcessSpec.of(cmd)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            return List.of();
        }

        List<LogEntry> entries = new ArrayList<>();
        for (String line : result.stdoutText().lines().toList()) {
            if (line.isBlank()) {
                continue;
            }

            String[] parts = line.split("\0", 4);
            if (parts.length < 4) {
                continue;
            }

            CommitSha sha = CommitSha.of(parts[0]);
            String author = parts[1];
            Instant timestamp = Instant.ofEpochSecond(Long.parseLong(parts[2]));
            String summary = parts[3];

            entries.add(new LogEntry(sha, author, timestamp, summary));
        }

        return entries;
    }

    @Override
    public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("blame");
        cmd.add("--porcelain");
        cmd.add("-L");
        cmd.add(lines.start() + "," + lines.end());
        cmd.add(commit.hex());
        cmd.add("--");
        cmd.add(path.value());

        ProcessResult result = runner.run(ProcessSpec.of(cmd)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            return List.of();
        }

        return parseBlameOutput(result.stdoutText());
    }

    private List<BlameLine> parseBlameOutput(String output) {
        List<BlameLine> blameLines = new ArrayList<>();
        String[] lines = output.split("\n", -1);

        CommitSha currentCommit = null;
        String currentAuthor = null;
        int currentStart = -1;
        int currentEnd = -1;

        Pattern commitPattern = Pattern.compile("^([0-9a-f]{40}) (\\d+) (\\d+).*");
        Pattern authorPattern = Pattern.compile("^author (.+)");

        for (String line : lines) {
            Matcher commitMatcher = commitPattern.matcher(line);
            if (commitMatcher.matches()) {
                // New commit, flush previous if exists
                if (currentCommit != null && currentAuthor != null) {
                    blameLines.add(new BlameLine(currentCommit, currentAuthor, LineRange.of(currentStart, currentEnd)));
                }

                currentCommit = CommitSha.of(commitMatcher.group(1));
                currentStart = Integer.parseInt(commitMatcher.group(3));
                currentEnd = currentStart;
                currentAuthor = null;
                continue;
            }

            Matcher authorMatcher = authorPattern.matcher(line);
            if (authorMatcher.matches()) {
                currentAuthor = authorMatcher.group(1);
                continue;
            }

            if (line.startsWith("\t")) {
                // This is content line, increment end
                if (currentCommit != null) {
                    currentEnd++;
                }
            }
        }

        // Flush last entry
        if (currentCommit != null && currentAuthor != null) {
            blameLines.add(new BlameLine(currentCommit, currentAuthor, LineRange.of(currentStart, currentEnd - 1)));
        }

        // Group consecutive lines from the same commit
        List<BlameLine> grouped = new ArrayList<>();
        BlameLine current = null;

        for (BlameLine bl : blameLines) {
            if (current == null) {
                current = bl;
            } else if (current.commit().equals(bl.commit())
                    && current.author().equals(bl.author())
                    && current.lines().end() + 1 == bl.lines().start()) {
                // Extend the range
                current = new BlameLine(
                        current.commit(),
                        current.author(),
                        LineRange.of(current.lines().start(), bl.lines().end()));
            } else {
                grouped.add(current);
                current = bl;
            }
        }

        if (current != null) {
            grouped.add(current);
        }

        return grouped;
    }

    @Override
    public void close() {
        batch.close();
        sizes.close();
    }

    private void validateGlob(String glob) {
        if (glob.contains("..")) {
            throw new IllegalArgumentException("glob must not contain ..: " + glob);
        }
    }
}
