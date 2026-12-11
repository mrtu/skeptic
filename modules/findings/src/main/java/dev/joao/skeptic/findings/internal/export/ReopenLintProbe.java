package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * See {@link ReopenProbe}. Lints {@link #BASE}, a clean file whose {@code 100-W2} a re-review fixed, then the same
 * file with {@code 100-W2} written back by the export's own reopen and a {@code human pass} row "Reopened by the
 * reviewer", against {@link #BASE} as the previous file. Cached, run and kept as {@link HumanPassProbe} does.
 */
public final class ReopenLintProbe implements ReopenProbe {

    /** A review file the skill's lint passes, with one open finding and one a re-review fixed. */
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
            | Review performed | 2026-01-03 |
            | Skill version | 2026-01-01 |
            | GitHub review state | REVIEW_REQUIRED |
            | CI | 1 success |
            | Verdict | Request Changes |

            ## Summary

            A probe file Skeptic lints to learn whether the linter accepts a closed finding coming back.

            ## Findings

            #### Warnings (should fix)

            ##### 100-W1 - Probe finding
            - **Where:** `src/Probe.java:1`
            - **Raised:** 2026-01-02 · **Status:** Open
            - **What:** The probe needs one finding.
            - **Failure:** Without one the log would have no row.
            - **Rule:** Correctness - probe

            ## Review log

            ### 2026-01-03 - re-review @ `1111111111` (skill 2026-01-01) - Request Changes

            Second pass. 100-W2 is fixed.

            | ID | Disposition | Rationale |
            |---|---|---|
            | 100-W1 | Open | Unchanged |
            | 100-W2 | Fixed | The probe fixed it |

            ### 2026-01-02 - initial review @ `1111111111` (skill 2026-01-01) - Request Changes

            First pass. Raised 100-W1 and 100-W2.

            | ID | Disposition | Rationale |
            |---|---|---|
            | 100-W1 | Open | Raised: the probe finding |
            | 100-W2 | Open | Raised: the second probe finding |

            ## Not verified

            - Nothing: this is a probe.

            ## Verdict

            **Request Changes.** 100-W1 is open.
            """;

    /** The reopen case of {@link HumanPassProbe}. */
    static final HumanPassProbe.Case REOPEN = new HumanPassProbe.Case(
            BASE,
            ReopenLintProbe::reopenFile,
            "a closed finding id coming back into the Findings section",
            "a reopen then takes a new id");

    private final HumanPassProbe probe;

    /** The probe an app shares: keyed on every file of {@code skillDir/scripts}, run on {@code executor}. */
    public ReopenLintProbe(ExportLint lint, Path skillDir, Clock clock, Executor executor) {
        this.probe = new HumanPassProbe(REOPEN, lint, skillDir, clock, executor);
    }

    @Override
    public LinterProbe.HumanPass sameId() {
        return probe.humanPass();
    }

    @Override
    public LinterProbe.HumanPass sameId(Duration wait) {
        return probe.humanPass(wait);
    }

    /**
     * {@link #BASE} with {@code 100-W2} reopened, as an export writes it. Its severity is a Blocker now, so the probe also
     * asks the linter about a reopen under a letter its severity no longer has (THR review T2-1): it stays under
     * Warnings.
     */
    static byte[] reopenFile() {
        ReviewFile base = ReviewFileParser.create()
                .parse(BASE.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
        FindingKey key = FindingKey.of("01JF0000000000000000000001");
        FindingFileId id = FindingFileId.parse("100-W2").orElseThrow();
        PendingEdit reopen = new PendingEdit(
                EditId.of("01JF0000000000000000000002"),
                HumanPassProbe.PR,
                key,
                EditPayload.Accept.reopen(
                        new FindingText(
                                "Second probe finding",
                                "`src/Probe.java:2`",
                                "The probe reopens this finding.",
                                Optional.of("Without it the probe proves nothing."),
                                "Correctness - probe"),
                        "the probe reopens it"),
                "probe",
                Instant.EPOCH);
        ExportPass.Subject subject = new ExportPass.Subject(
                key,
                Optional.of(id),
                FindingStatus.FIXED,
                "FILE",
                // A severity changed while it was open: the reopen still goes under the id's letter (R014, T2-1)
                Severity.BLOCKER,
                "Second probe finding",
                Optional.of(LocalDate.of(2026, 1, 2)));
        ExportPass.Outcome built = ExportPass.build(
                base, List.of(reopen), Map.of(key, subject), LocalDate.of(2026, 1, 4), LogEntryKind.HUMAN_PASS);
        if (!(built instanceof ExportPass.Built b)) {
            throw new IllegalStateException("the reopen probe's file could not be built: " + built);
        }
        return ReviewFileWriter.create().write(b.file());
    }
}
