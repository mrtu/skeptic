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
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * See {@link LinterProbe}. Lints {@link #BASE}, a clean review file with one initial review, then the same file with a
 * {@code human pass} entry appended by {@link ReviewFileEditor}, as an export appends it, against {@link #BASE} as the
 * previous file. Cached by the script's SHA-256.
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

    private final ExportLint lint;
    private final Path script;
    private Optional<HumanPass> cached = Optional.empty();

    /**
     * A probe of {@code lint}, the linter of {@code script}.
     *
     * @param script {@code review_lint.py}: its bytes key the cache
     */
    public HumanPassProbe(ExportLint lint, Path script) {
        this.lint = lint;
        this.script = script;
    }

    @Override
    public synchronized HumanPass humanPass() {
        String hash;
        try {
            hash = sha256(Files.readAllBytes(script));
        } catch (IOException e) {
            return new HumanPass(Support.UNKNOWN, "the linter " + script + " could not be read: " + e.getMessage(), "");
        }
        if (cached.isPresent() && cached.get().scriptSha256().equals(hash)) {
            return cached.get();
        }
        HumanPass result = probe(hash);
        if (result.support() != Support.UNKNOWN) {
            cached = Optional.of(result);
        }
        return result;
    }

    private HumanPass probe(String hash) {
        Path dir;
        try {
            dir = Files.createTempDirectory("skeptic-lint-probe-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Path previous = write(dir.resolve("previous.md"), BASE.getBytes(StandardCharsets.UTF_8));
            LintResult base = lint.lint(previous, PR, SKILL, Optional.empty());
            if (base.outcome() != LintResult.Outcome.PASSED) {
                return new HumanPass(
                        Support.UNKNOWN,
                        "the linter did not pass the probe's file without a human pass entry, so the probe proves"
                                + " nothing: " + base.rawOutput(),
                        hash);
            }
            Path file = write(dir.resolve(NAME), humanPassFile());
            LintResult pass = lint.lint(file, PR, SKILL, Optional.of(previous));
            return switch (pass.outcome()) {
                case PASSED -> new HumanPass(Support.ACCEPTED, "the linter accepts a human pass entry", hash);
                case FAILED ->
                    new HumanPass(
                            Support.REJECTED,
                            "the linter rejects a human pass entry (skill edit 2 adds it): "
                                    + pass.violations().stream()
                                            .filter(LintViolation::isError)
                                            .map(v -> v.ruleId() + ": " + v.message())
                                            .collect(Collectors.joining("; ")),
                            hash);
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
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
