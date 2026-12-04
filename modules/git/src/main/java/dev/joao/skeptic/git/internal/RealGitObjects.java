package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link GitObjects} implementation over a repository clone. Blobs come from one long-lived
 * {@code git cat-file --batch}, other reads run a git command each.
 */
public final class RealGitObjects implements GitObjects, AutoCloseable {
    private final ProcessRunner runner;
    private final Path repoPath;
    private final CatFileBatch batch;

    public RealGitObjects(ProcessRunner runner, Path repoPath) {
        this.runner = runner;
        this.repoPath = repoPath;
        this.batch = new CatFileBatch(runner, repoPath);
    }

    @Override
    public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
        return batch.blob(commit.hex() + ":" + path.value());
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
        ProcessResult result = runner.run(ProcessSpec.of("git", "ls-tree", "-r", "--name-only", commit.hex())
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
        return result.stdoutText()
                .lines()
                .filter(line -> !line.isBlank())
                .filter(line -> pattern.matcher(line).matches())
                .map(RepoPath::of)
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

    @Override
    public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
        validateGlob(pathGlob);

        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("grep");
        cmd.add("-E"); // Extended regex
        cmd.add("-n"); // Show line numbers
        cmd.add("-e"); // The pattern is never read as an option, e.g. --open-files-in-pager=<cmd>
        cmd.add(pattern);
        cmd.add(commit.hex());

        // Add path restriction
        cmd.add("--");
        cmd.add(pathGlob);

        ProcessResult result = runner.run(ProcessSpec.of(cmd)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (result.exitCode() != 0 && result.exitCode() != 1) {
            // exit 1 means no matches, which is fine
            return List.of();
        }

        List<GrepMatch> matches = new ArrayList<>();
        for (String line : result.stdoutText().lines().limit(limit).toList()) {
            // Format when grepping a commit: commit:path:line:text
            // We need to skip the commit SHA at the front
            int firstColon = line.indexOf(':');
            if (firstColon < 0) {
                continue;
            }
            int secondColon = line.indexOf(':', firstColon + 1);
            if (secondColon < 0) {
                continue;
            }
            int thirdColon = line.indexOf(':', secondColon + 1);
            if (thirdColon < 0) {
                continue;
            }

            String path = line.substring(firstColon + 1, secondColon);
            int lineNum = Integer.parseInt(line.substring(secondColon + 1, thirdColon));
            String text = line.substring(thirdColon + 1);

            matches.add(new GrepMatch(RepoPath.of(path), lineNum, text));
        }

        return matches;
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
    }

    private void validateGlob(String glob) {
        if (glob.contains("..")) {
            throw new IllegalArgumentException("glob must not contain ..: " + glob);
        }
    }
}
