package dev.joao.skeptic.app.api.prs;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * A small repository in memory and a synced PR over it, for the workspace endpoints. The base has a service, a
 * file the head renames, one it deletes, a binary and a file over the code endpoint's size limit. The base branch
 * moved on ({@code tip}), the PR was pushed twice ({@code head}, {@code head2}), and one commit is in the
 * repository but pinned by no PR ({@code other}).
 */
public final class WorkspaceFixture {

    public static final String SERVICE = "src/main/java/a/Service.java";
    public static final String OLD = "src/main/java/a/Old.java";
    public static final String RENAMED = "src/main/java/a/New.java";
    public static final String GONE = "src/main/java/a/Gone.java";
    public static final String ADDED = "src/main/java/a/Added.java";
    public static final String BINARY = "docs/blob.bin";
    public static final String BIG = "docs/big.txt";
    public static final String GENERATED = "docs/generated.txt";
    public static final String HOSTILE = "<script>alert('x')</script> & \"quotes\"  ";

    public static final InMemoryGit GIT = InMemoryGit.of(spec());

    private WorkspaceFixture() {}

    /**
     * Replaces the clone's git with the repository in memory, the skill's linter with {@link FakeLint}, and the linter
     * probe with one that accepts a human pass.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Beans {
        @Bean
        @Primary
        InMemoryGit workspaceGit() {
            return GIT;
        }

        @Bean
        @Primary
        FakeLint workspaceLint() {
            return new FakeLint();
        }

        /** The fake linter takes a human pass, so edits and exports are open (W-1). */
        @Bean
        @Primary
        LinterProbe workspaceLinterProbe() {
            return LinterProbe.accepting();
        }
    }

    /**
     * The skill's linter, by markers in the file: {@code LINT-FAIL} fails it with a hostile error line,
     * {@code LINT-UNAVAILABLE} is a linter that could not run, and {@code EXPORT-LINT-FAIL} passes the file as it is
     * but fails what an export makes of it (a lint with {@code --previous}). Anything else passes.
     */
    public static final class FakeLint implements ExportLint {
        @Override
        public LintResult lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous) {
            String text;
            try {
                text = Files.readString(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (text.contains("EXPORT-LINT-FAIL")) {
                return previous.isPresent()
                        ? LintResult.failed(List.of(LintViolation.of("R041", 9, "exported badly")), "raw")
                        : LintResult.passed("ok");
            }
            if (text.contains("LINT-FAIL")) {
                return LintResult.failed(List.of(LintViolation.of("R022", 3, HOSTILE)), "raw");
            }
            return text.contains("LINT-UNAVAILABLE")
                    ? LintResult.linterError("python3 not found")
                    : LintResult.passed("ok");
        }
    }

    public static CommitSha sha(String name) {
        return GIT.sha(name);
    }

    /** {@code n} numbered lines, each ending in a newline. */
    public static String lines(String prefix, int n) {
        return IntStream.rangeClosed(1, n)
                .mapToObj(i -> prefix + " line " + i + "\n")
                .collect(Collectors.joining());
    }

    /** Line {@code line} (1-based) of {@code path} at a commit, without its newline. */
    public static String line(String commit, String path, int line) {
        String text = new String(
                GIT.blob(sha(commit), RepoPath.of(path)).orElseThrow(), java.nio.charset.StandardCharsets.UTF_8);
        return text.split("\n", -1)[line - 1];
    }

    private static RepoSpec spec() {
        Map<String, String> base = new LinkedHashMap<>();
        base.put(SERVICE, lines("service", 30));
        base.put(OLD, lines("old", 12));
        base.put(GONE, lines("gone", 5));
        base.put(BINARY, "abc\0def");
        base.put(BIG, "x".repeat(4 * 1024 * 1024 + 1));

        Map<String, String> head = new LinkedHashMap<>(base);
        head.put(
                SERVICE,
                edit(lines("service", 30), 5, "service changed 5")
                        .replace("service line 20\n", "service line 20\nservice added A\nservice added B\n"));
        head.remove(OLD);
        head.put(RENAMED, edit(lines("old", 12), 4, "old changed 4"));
        head.remove(GONE);
        head.put(ADDED, lines("added", 3));
        head.put(GENERATED, lines("generated", 3001));

        Map<String, String> head2 = new LinkedHashMap<>(head);
        head2.put(SERVICE, edit(head.get(SERVICE), 27, "service changed 27"));

        return RepoSpec.builder()
                .commit("base", List.of(), base)
                .change("tip", "base", Map.of("README.md", "tip\n"))
                .commit("head", List.of("base"), head)
                .commit("head2", List.of("head"), head2)
                .change("other", "base", Map.of("secret.txt", "not pinned by any PR\n"))
                .build();
    }

    private static String edit(String text, int line, String replacement) {
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        lines.set(line - 1, replacement);
        return String.join("\n", lines);
    }

    /** The snapshot sync would record for {@code head} of {@code pr}, with a thread on a line and one on the PR. */
    public static PrSnapshot snapshot(int pr, String head, Instant syncedAt) {
        PrNumber number = PrNumber.of(pr);
        PrContext context = new PrContext(
                number,
                "Workspace " + pr,
                "someone",
                "body",
                "OPEN",
                "master",
                sha("base"),
                List.of(),
                List.of(),
                List.of(new CiCheck("build", "success", List.of(), List.of())),
                List.of(
                        new ReviewThread(
                                "thread-1",
                                Optional.of(RepoPath.of(SERVICE)),
                                Optional.of(21),
                                false,
                                List.of(new ThreadComment("reviewer", HOSTILE, syncedAt))),
                        new ReviewThread(
                                "thread-2",
                                Optional.empty(),
                                Optional.empty(),
                                true,
                                List.of(new ThreadComment("reviewer", "On the whole PR", syncedAt)))));
        return new PrSnapshot(
                number,
                "Workspace " + pr,
                "someone",
                "https://github.com/netspringio/netspring/pull/" + pr,
                "master",
                sha(head),
                sha("base"),
                sha("tip"),
                syncedAt,
                context);
    }

    /** Submits a finding on head lines of {@code path} as a review job of {@code pr} would. */
    public static void submit(
            SubmissionSink sink, JobId job, int pr, String head, String id, String path, Side side, int line) {
        ReviewScope scope = new ReviewScope(job, PrNumber.of(pr), sha("tip"), sha(head), Set.of());
        String commit = side == Side.HEAD ? head : "base";
        FindingFileId fileId = FindingFileId.parse(pr + "-" + id).orElseThrow();
        SubmissionResult result = sink.submitFinding(
                scope,
                new FindingSubmission(
                        fileId,
                        fileId.letter(),
                        "Finding " + id + " " + HOSTILE,
                        Introduced.INTRODUCED,
                        List.of(new AnchorInput(
                                side,
                                RepoPath.of(path),
                                LineRange.line(line),
                                line(commit, path, line),
                                AnchorRole.PRIMARY)),
                        List.of()));
        if (!(result instanceof SubmissionResult.Accepted)) {
            throw new AssertionError("submission refused: " + result);
        }
    }

    /** Writes a review file for {@code pr} into {@code dir}. */
    public static Path writeReviewFile(Path dir, int pr, String text) {
        try {
            Files.createDirectories(dir);
            return Files.writeString(dir.resolve("NO-ISSUE_pr_" + pr + "_review.md"), text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A minimal review file with one finding block per id, whose body quotes {@code HOSTILE}. */
    public static String reviewFile(int pr, String marker, String... ids) {
        StringBuilder text = new StringBuilder();
        text.append("# PR #").append(pr).append(" Review - Workspace\n\n");
        text.append("| Review metadata | |\n|---|---|\n");
        text.append("| PR | [#")
                .append(pr)
                .append("](https://github.com/example/repo/pull/")
                .append(pr)
                .append(") |\n");
        text.append("| Reviewed at head | `").append(sha("head").hex()).append("` |\n");
        text.append("| Review performed | 2026-12-01 |\n");
        text.append("| Skill version | 2026-09-09 |\n");
        text.append("| Verdict | Request Changes |\n\n");
        text.append("## Summary\n\n").append(marker).append("\n\n## Findings\n\n#### Warnings (should fix)\n\n");
        for (String id : ids) {
            text.append("##### ")
                    .append(pr)
                    .append('-')
                    .append(id)
                    .append(" - Finding ")
                    .append(id)
                    .append('\n');
            text.append("- **Where:** `").append(SERVICE).append(":5`\n");
            text.append("- **Raised:** 2026-12-01 · **Status:** Open\n");
            text.append("- **What:** ").append(HOSTILE).append('\n');
            text.append("- **Failure:** It breaks.\n");
            text.append("- **Rule:** Rule\n\n");
        }
        text.append("## Verdict\n\n**Request Changes.**\n");
        return text.toString();
    }

    /** Severity of a finding id such as {@code W1}. */
    public static Severity severity(String id) {
        return Severity.fromLetter(id.charAt(0)).orElseThrow();
    }
}
