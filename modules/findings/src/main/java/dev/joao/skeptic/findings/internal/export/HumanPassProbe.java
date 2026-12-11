package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.edit.LogRow;
import dev.joao.skeptic.reviewfile.edit.NewLogEntry;
import dev.joao.skeptic.reviewfile.edit.ReviewFileEditor;
import dev.joao.skeptic.reviewfile.edit.Verdict;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * See {@link LinterProbe}. Lints {@link #BASE}, a clean review file with one initial review, then the same file with a
 * {@code human pass} entry appended by {@link ReviewFileEditor}, as an export appends it, against {@link #BASE} as the
 * previous file. Cached by the hash of the scripts, run on an executor, an {@code UNKNOWN} answer kept a while (F13-4).
 */
public final class HumanPassProbe implements LinterProbe {
    static final PrNumber PR = PrNumber.of(100);
    static final String NAME = "NO-ISSUE_pr_100_review.md";
    static final LocalDate SKILL = LocalDate.of(2026, 1, 1);

    /** A review file the skill's lint passes with no warning. */
    static final String BASE = """
            # PR #100 Review - Skeptic linter probe

            | Review metadata | |
            |---|---|
            | PR | #100 |
            | Repo | skeptic/probe |
            | Author | skeptic |
            | Reviewed at head | `1111111111111111111111111111111111111111` |
            | Head committed | 2026-01-01 09:00:00 +00:00 |
            | Base branch | `master` |
            | Base SHA | `2222222222222222222222222222222222222222` |
            | Stack position | 1 of 1 (not stacked) |
            | Review performed | 2026-01-02 |
            | Skill version | 2026-01-01 |
            | GitHub review state | REVIEW_REQUIRED |
            | CI | 1 success |
            | Verdict | Request Changes |

            ## Summary

            A probe file Skeptic lints to learn which log entry kinds the linter accepts.

            ## Findings

            #### Warnings (should fix)

            ##### 100-W1 - Probe finding
            - **Where:** `src/Probe.java:1`
            - **Raised:** 2026-01-02 · **Status:** Open
            - **What:** The probe needs one finding.
            - **Failure:** Without one the log would have no row.
            - **Rule:** Correctness - probe

            ## Review log

            ### 2026-01-02 - initial review @ `1111111111` (skill 2026-01-01) - Request Changes

            First pass. Raised 100-W1.

            | ID | Disposition | Rationale |
            |---|---|---|
            | 100-W1 | Open | Raised: the probe finding |

            ## Not verified

            - Nothing: this is a probe.

            ## Verdict

            **Request Changes.** 100-W1 is open.
            """;

    /** How long an {@code UNKNOWN} answer is kept before the linter is probed again (F13-4). */
    public static final Duration UNKNOWN_KEPT = Duration.ofMinutes(1);

    /**
     * What one probe lints: a base file the linter must pass, then a candidate written by the editor an export uses,
     * against the base as the previous file.
     *
     * @param what what the candidate tries, for the answers' words, such as "a human pass entry"
     * @param later why the linter may reject it, for a rejection's words
     */
    record Case(String base, java.util.function.Supplier<byte[]> candidate, String what, String later) {}

    /** The {@code human pass} probe (W-1). */
    static final Case HUMAN_PASS =
            new Case(BASE, HumanPassProbe::humanPassFile, "a human pass entry", "skill edit 2 adds it");

    private final ExportLint lint;
    private final Case probing;
    private final Path script;
    private final Optional<Path> scripts;
    private final Clock clock;
    private final Executor executor;
    private final Duration unknownKept;

    /** The last answer, when it was given, and for which content of the scripts. Guarded by {@code this}. */
    private Optional<Answer> last = Optional.empty();
    /** The probe that runs, for which content. Guarded by {@code this}. */
    private Optional<Running> running = Optional.empty();

    private record Answer(HumanPass pass, Instant at) {}

    private record Running(String key, CompletableFuture<HumanPass> answer) {}

    /**
     * A probe of {@code lint}, the linter of {@code script}, keyed on the script's bytes alone and run on the caller's
     * thread, with no {@code UNKNOWN} kept. Kept for the app's wiring until it moves to the skill directory form.
     *
     * @param script {@code review_lint.py}: its bytes key the cache
     */
    public HumanPassProbe(ExportLint lint, Path script) {
        this(lint, script, Optional.empty(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Runnable::run, Duration.ZERO);
    }

    /**
     * The probe an app shares (F13-4): keyed on every file of {@code skillDir/scripts}, run on {@code executor}, an
     * {@code UNKNOWN} answer kept for {@link #UNKNOWN_KEPT}.
     */
    public HumanPassProbe(ExportLint lint, Path skillDir, Clock clock, Executor executor) {
        this(HUMAN_PASS, lint, skillDir, clock, executor);
    }

    /** The probe of {@code probing}, as the app shares one: keyed on the skill's scripts, run on {@code executor}. */
    HumanPassProbe(Case probing, ExportLint lint, Path skillDir, Clock clock, Executor executor) {
        this(
                probing,
                lint,
                skillDir.resolve("scripts").resolve("review_lint.py"),
                Optional.of(skillDir.resolve("scripts")),
                clock,
                executor,
                UNKNOWN_KEPT);
    }

    private HumanPassProbe(
            ExportLint lint,
            Path script,
            Optional<Path> scripts,
            Clock clock,
            Executor executor,
            Duration unknownKept) {
        this(HUMAN_PASS, lint, script, scripts, clock, executor, unknownKept);
    }

    private HumanPassProbe(
            Case probing,
            ExportLint lint,
            Path script,
            Optional<Path> scripts,
            Clock clock,
            Executor executor,
            Duration unknownKept) {
        this.probing = probing;
        this.lint = lint;
        this.script = script;
        this.scripts = scripts;
        this.clock = clock;
        this.executor = executor;
        this.unknownKept = unknownKept;
    }

    @Override
    public HumanPass humanPass() {
        return humanPass(Duration.ZERO);
    }

    @Override
    public HumanPass humanPass(Duration wait) {
        // Hashing reads a few small files: done outside the lock, which is never held while the linter runs
        String key;
        try {
            key = key();
        } catch (IOException | UncheckedIOException e) {
            return new HumanPass(Support.UNKNOWN, "the linter " + script + " could not be read: " + e.getMessage(), "");
        }
        boolean waits = !wait.isZero() && !wait.isNegative();
        CompletableFuture<HumanPass> answer;
        boolean start = false;
        synchronized (this) {
            // A caller that can wait (a job) is not given a kept UNKNOWN: it starts or joins a probe (F16-5)
            Optional<HumanPass> fresh = fresh(key).filter(p -> !waits || p.support() != Support.UNKNOWN);
            if (fresh.isPresent()) {
                return fresh.get();
            }
            if (running.isPresent() && running.get().key().equals(key)) {
                answer = running.get().answer();
            } else {
                answer = new CompletableFuture<>();
                running = Optional.of(new Running(key, answer));
                start = true;
            }
        }
        if (start) {
            CompletableFuture<HumanPass> started = answer;
            try {
                executor.execute(() -> run(key, started));
            } catch (RuntimeException e) {
                // Never on the caller's thread, which may be a request's (F16-5). Any exception, not only a
                // rejection, or the key would stay "being probed" (wave M3b review)
                finish(
                        started,
                        new HumanPass(
                                Support.UNKNOWN, "the linter probe could not be started: " + e.getMessage(), key));
            }
        }
        if (waits) {
            try {
                return answer.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                // Answered below from what is known
            }
        }
        if (answer.isDone() && !answer.isCompletedExceptionally()) {
            return answer.join();
        }
        synchronized (this) {
            return last.map(Answer::pass)
                    .filter(p -> p.scriptSha256().equals(key))
                    .orElseGet(() -> new HumanPass(
                            Support.UNKNOWN,
                            "the linter is being probed for whether it accepts " + probing.what() + ", ask again"
                                    + " shortly",
                            key));
        }
    }

    /** The last answer for {@code key}, unless it is an {@code UNKNOWN} older than {@link #unknownKept}. */
    private Optional<HumanPass> fresh(String key) {
        return last.filter(a -> a.pass().scriptSha256().equals(key))
                .filter(a ->
                        a.pass().support() != Support.UNKNOWN || clock.instant().isBefore(a.at().plus(unknownKept)))
                .map(Answer::pass);
    }

    private void run(String key, CompletableFuture<HumanPass> answer) {
        // An Error ends the probe too: its waiters are answered and the key is no longer "being probed" (F16-5)
        HumanPass result = new HumanPass(Support.UNKNOWN, "the probe stopped on an error", key);
        try {
            result = probe(key);
        } catch (RuntimeException e) {
            result = new HumanPass(Support.UNKNOWN, "the probe failed: " + e.getMessage(), key);
        } finally {
            finish(answer, result);
        }
    }

    /** Keeps {@code result} as the last answer, ends the probe that runs, and answers its waiters. */
    private void finish(CompletableFuture<HumanPass> answer, HumanPass result) {
        synchronized (this) {
            last = Optional.of(new Answer(result, clock.instant()));
            if (running.isPresent() && running.get().answer() == answer) {
                running = Optional.empty();
            }
        }
        answer.complete(result);
    }

    /** The hash the answer is cached by: of the script, or of every regular file of the scripts directory. */
    private String key() throws IOException {
        byte[] scriptBytes = Files.readAllBytes(script);
        if (scripts.isEmpty()) {
            return sha256(scriptBytes);
        }
        Path dir = scripts.get();
        MessageDigest digest = digest();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(p -> dir.relativize(p).toString()))
                    .toList();
        }
        for (Path file : files) {
            digest.update(dir.relativize(file).toString().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Files.readAllBytes(file));
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private HumanPass probe(String hash) {
        Path dir;
        try {
            dir = Files.createTempDirectory("skeptic-lint-probe-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Path previous = write(dir.resolve("previous.md"), probing.base().getBytes(StandardCharsets.UTF_8));
            LintResult base = lint.lint(previous, PR, SKILL, Optional.empty());
            if (base.outcome() != LintResult.Outcome.PASSED) {
                return new HumanPass(
                        Support.UNKNOWN,
                        "the linter did not pass the probe's file without " + probing.what()
                                + ", so the probe proves nothing: " + base.rawOutput(),
                        hash);
            }
            Path file = write(dir.resolve(NAME), probing.candidate().get());
            LintResult pass = lint.lint(file, PR, SKILL, Optional.of(previous));
            return switch (pass.outcome()) {
                case PASSED -> new HumanPass(Support.ACCEPTED, "the linter accepts " + probing.what(), hash);
                case FAILED -> {
                    List<String> errors = pass.violations().stream()
                            .filter(LintViolation::isError)
                            .map(v -> v.ruleId() + ": " + v.message())
                            .toList();
                    yield new HumanPass(
                            Support.REJECTED,
                            "the linter rejects " + probing.what() + " (" + probing.later() + "): "
                                    + String.join("; ", errors),
                            hash,
                            errors);
                }
                case LINTER_ERROR ->
                    new HumanPass(Support.UNKNOWN, "the linter could not run: " + pass.rawOutput(), hash);
            };
        } finally {
            delete(dir);
        }
    }

    /** {@link #BASE} with a human pass entry, as an export writes one. */
    static byte[] humanPassFile() {
        ReviewFile base = ReviewFileParser.create()
                .parse(BASE.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 1, 3),
                LogEntryKind.HUMAN_PASS,
                CommitSha.of("1111111111111111111111111111111111111111"),
                SKILL,
                Verdict.REQUEST_CHANGES,
                "Edits the reviewer made in Skeptic: 1 finding's text edited. No code was reviewed in this pass.",
                List.of(LogRow.of(
                        FindingFileId.parse("100-W1").orElseThrow(), Disposition.OPEN, "Text edited by the reviewer")));
        EditResult<ReviewFile> appended = ReviewFileEditor.appendLogEntry(base, entry);
        return ReviewFileWriter.create().write(appended.orElseThrow());
    }

    private static Path write(Path path, byte[] bytes) {
        try {
            return Files.write(path, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            // A temporary directory left behind is harmless
        }
    }

    private static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
