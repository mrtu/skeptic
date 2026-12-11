package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.events.Actor;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Writes a PR's pending edits into its review file (DESIGN §7.8).
 *
 * <p>Under a per-PR lock, the export:
 *
 * <ol>
 *   <li>reads the review file and lints it as it is. A file that fails is read-only: {@link ExportResult.ReadOnly}.
 *   <li>applies the pending edits through {@code ReviewFileEditor} in its documented order: text edits, then each
 *       added or accepted finding inserted with the next free id for its letter (allocated now, from the file as read
 *       under the lock), then each voided finding removed, then one log entry with a row for every id in the file,
 *       which also records the severity changes.
 *   <li>lints the result against the file as read ({@code --previous}), then promotes it with the byte check.
 *   <li>on success, in the same transaction as the promotion, marks the edits exported by the job, gives added and
 *       accepted findings their ids, and stores the new severities, titles, statuses and dispositions.
 * </ol>
 *
 * Any other outcome writes nothing and leaves the edits pending.
 *
 * <p>The lock is held in this process: two exports of one PR never interleave, whether or not the caller also holds the
 * jobs module's PR writer lock. The byte check covers writers outside the process.
 */
public interface Exporter {

    /** Recorded in the findings' history as Skeptic's ({@code SYSTEM}), with the request's job. */
    ExportResult export(ExportRequest request);

    /**
     * {@link #export(ExportRequest)}, recorded in each changed finding's history as made by {@code actor}: the export
     * job for an export the user started, the review or carry job for an export inside one. An exporter that keeps no
     * history (a test's) ignores the actor.
     */
    default ExportResult export(ExportRequest request, Actor actor) {
        return export(request);
    }

    /**
     * Completes an earlier export of the PR that promoted its file and died before its store committed (E-5), and
     * nothing else: no pending edit is written. For a caller that would otherwise answer "nothing pending" without
     * running the export, since the attempt's edits may all have been undone since (wave M3b review, N19-3). Reads no
     * file and runs no lint when the PR has no such attempt.
     *
     * @return the completed attempt, empty when there was none to complete or the file can't be read
     */
    Optional<ExportResult.Exported> recover(ExportRequest request);

    /** {@link #recover(ExportRequest)}, recorded in the findings' history as made by {@code actor}. */
    default Optional<ExportResult.Exported> recover(ExportRequest request, Actor actor) {
        return recover(request);
    }

    /**
     * Why an export of the file as it is now would be refused before any edit is applied: {@link ExportResult.ReadOnly}
     * for a file that fails the lint, {@link ExportResult.Refused} for a missing file or a linter that could not run.
     * Empty when the file can take an export. For the UI's read-only flag. Runs the lint.
     */
    Optional<ExportResult> refusal(PrNumber pr, Path reviewFile);
}
