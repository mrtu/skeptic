package dev.joao.skeptic.workflows.internal.export;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import dev.joao.skeptic.workflows.export.ExportOutcome;
import dev.joao.skeptic.workflows.internal.review.LogEntryEvents;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * One export of a PR's pending edits for a job: looks for pending edits, then for the review file in the reviews
 * directory (as the review handler does), then runs the exporter. The caller holds the PR writer lock: it is the
 * {@code export} job or the {@code review} job that exports first.
 */
public final class PrExport {
    /** The longest three-way diff an {@code export-conflict} event carries. */
    static final int DIFF_LIMIT = 64 * 1024;

    private final Path reviewsDir;
    private final LogEntryKind kind;
    private final Exporter exporter;
    private final PendingEdits edits;
    private final JobEvents events;
    private final Function<JobId, Actor> actor;

    /**
     * @param actor who the findings' history says made the export: the job, as the kind of job it is (the export job,
     *     the review that exports first, the carry)
     */
    public PrExport(
            Path reviewsDir,
            LogEntryKind kind,
            Exporter exporter,
            PendingEdits edits,
            JobEvents events,
            Function<JobId, Actor> actor) {
        this.reviewsDir = reviewsDir;
        this.kind = kind;
        this.exporter = exporter;
        this.edits = edits;
        this.events = events;
        this.actor = actor;
    }

    /** What one attempt found or did. */
    public sealed interface Attempt {
        /** The PR has no pending edit: nothing was read or run. */
        record NoPendingEdits() implements Attempt {}

        /** The PR has pending edits and no review file to write them into. */
        record NoReviewFile(int pending) implements Attempt {}

        /** Several review files for the PR, or one that is not a regular file. */
        record AmbiguousFile(String message) implements Attempt {}

        /** The exporter ran on {@code file}. */
        record Ran(Path file, ExportResult result) implements Attempt {}
    }

    /** Runs the export for {@code pr} as {@code job}. Emits {@code export-started} and, on a conflict, the diff. */
    public Attempt run(PrNumber pr, JobId job) throws IOException {
        Optional<ReviewFiles.ExistingReview> existing;
        try {
            existing = ReviewFiles.existing(reviewsDir, pr);
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            return edits.pending(pr).isEmpty()
                    ? new Attempt.NoPendingEdits()
                    : new Attempt.AmbiguousFile(String.valueOf(e.getMessage()));
        }
        if (existing.isPresent()) {
            // An earlier export that promoted the file and died before its store committed is completed first, also
            // when every edit it wrote was undone since and nothing is pending (wave M3b review, N19-3)
            Path file = reviewsDir.resolve(existing.get().name());
            Optional<ExportResult.Exported> recovered =
                    exporter.recover(new ExportRequest(pr, file, job, kind), actor.apply(job));
            if (recovered.isPresent() && edits.pending(pr).isEmpty()) {
                events.emit(job, "export-recovered", "completed an export of PR " + pr.value() + " that stopped");
                // The file before that export is gone: its entry is the newest
                read(file).ifPresent(after -> LogEntryEvents.emitNewest(events, job, after));
                return new Attempt.Ran(file, recovered.get());
            }
        }
        List<PendingEdit> pending = edits.pending(pr);
        if (pending.isEmpty()) {
            return new Attempt.NoPendingEdits();
        }
        if (existing.isEmpty()) {
            return new Attempt.NoReviewFile(pending.size());
        }
        Path file = reviewsDir.resolve(existing.get().name());
        events.emit(job, "export-started", pending.size() + " pending edit(s) of PR " + pr.value() + " into " + file);
        Optional<byte[]> before = read(file);
        ExportResult result = exporter.export(new ExportRequest(pr, file, job, kind), actor.apply(job));
        if (result instanceof ExportResult.Conflict conflict) {
            events.emit(job, "export-conflict", cut(conflict.threeWayDiff()));
        }
        if (result instanceof ExportResult.Exported) {
            // Under the PR writer lock: the entries the file gained are the export's (UX3-4)
            Optional<byte[]> after = read(file);
            if (after.isPresent() && before.isPresent()) {
                LogEntryEvents.emitWritten(events, job, before, after.get());
            } else if (after.isPresent()) {
                LogEntryEvents.emitNewest(events, job, after.get());
            }
        }
        return new Attempt.Ran(file, result);
    }

    /** The job ending of an attempt (DESIGN §5.2), as the {@code export} job reports it. */
    public static ExportOutcome outcome(Attempt attempt, PrNumber pr, Path reviewsDir) {
        return switch (attempt) {
            case Attempt.NoPendingEdits none ->
                ExportOutcome.succeeded("NOTHING_PENDING", "PR " + pr.value() + " has no pending edit");
            case Attempt.NoReviewFile none ->
                ExportOutcome.failed(
                        "NO_REVIEW_FILE",
                        "PR " + pr.value() + " has " + none.pending() + " pending edit(s) and no review file in "
                                + reviewsDir + ". Run a review first: its plan carries the edits");
            case Attempt.AmbiguousFile ambiguous ->
                ExportOutcome.needsAttention("AMBIGUOUS_REVIEW_FILE", ambiguous.message());
            case Attempt.Ran ran -> outcome(ran.file(), ran.result());
        };
    }

    /** The job ending of an export of {@code file} that ran. */
    public static ExportOutcome outcome(Path file, ExportResult result) {
        return switch (result) {
            case ExportResult.Exported exported ->
                ExportOutcome.succeeded(
                        "EXPORTED",
                        exported.edits().size() + " edit(s) written into " + file
                                + (exported.newIds().isEmpty()
                                        ? ""
                                        : ", new ids "
                                                + exported.newIds().values().stream()
                                                        .map(Object::toString)
                                                        .collect(Collectors.joining(", ")))
                                + lapsed(exported.lapsed()));
            case ExportResult.NothingPending nothing ->
                ExportOutcome.succeeded(
                        "NOTHING_PENDING",
                        "nothing to write"
                                + (nothing.waiting() == 0
                                        ? ""
                                        : ", " + nothing.waiting() + " edit(s) of drafts wait for an accept")
                                + lapsed(nothing.lapsed()));
            case ExportResult.ReadOnly readOnly ->
                ExportOutcome.needsAttention(
                        "READ_ONLY",
                        file + " fails the linter as it is, so it takes no export until a review or the user fixes it."
                                + " The edits stay pending and reach the next review through its plan: "
                                + violations(readOnly.errors()));
            case ExportResult.LintFailed failed ->
                ExportOutcome.needsAttention(
                        "LINT_FAILED",
                        "the exported file failed the linter, nothing was written and the edits stay pending: "
                                + violations(failed.errors()));
            case ExportResult.Conflict conflict ->
                ExportOutcome.needsAttention(
                        "CONFLICT",
                        file + " changed on disk during the export, so nothing was written and the edits stay"
                                + " pending. The export-conflict event has the three-way diff. Export again");
            case ExportResult.Refused refused -> ExportOutcome.failed("REFUSED", String.join("; ", refused.reasons()));
        };
    }

    /** The edits an export closed because the file had closed their finding (W-2), for the outcome's reason. */
    static String lapsed(List<ExportResult.Lapsed> lapsed) {
        if (lapsed.isEmpty()) {
            return "";
        }
        return ". " + lapsed.size() + " edit(s) lapsed: "
                + lapsed.stream().map(ExportResult.Lapsed::reason).distinct().collect(Collectors.joining("; "));
    }

    static String violations(List<LintViolation> errors) {
        return errors.stream()
                .map(v -> v.ruleId() + v.line().map(l -> " line " + l).orElse("") + ": " + v.message())
                .collect(Collectors.joining("; "));
    }

    /** The file's bytes, empty when it cannot be read: the exporter reports that, not the record of its entries. */
    private static Optional<byte[]> read(Path file) {
        try {
            return Optional.of(Files.readAllBytes(file));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    static String cut(String text) {
        return text.length() <= DIFF_LIMIT
                ? text
                : text.substring(0, DIFF_LIMIT) + "\n[" + (text.length() - DIFF_LIMIT) + " more characters cut]";
    }
}
