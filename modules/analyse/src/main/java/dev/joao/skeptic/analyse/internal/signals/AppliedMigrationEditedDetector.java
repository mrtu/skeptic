package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code applied-migration-edited}: a Flyway versioned migration (the rules' {@code migrationFiles}, such as
 * {@code V12__add_column.sql}) that exists at the merge-base and that the PR edits, renames or deletes. Being on the
 * base branch, it may have run in some environment already. A migration the PR adds, or a repeatable {@code R__} one,
 * is not a signal. Diff only.
 */
public final class AppliedMigrationEditedDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.APPLIED_MIGRATION_EDITED;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        for (FileDiff file : context.diff().files()) {
            if (file.change() == ChangeType.ADDED
                    || file.change() == ChangeType.COPIED
                    || file.basePath().isEmpty()) {
                continue;
            }
            RepoPath base = file.basePath().get();
            if (!context.rules().isMigrationFile(base)) {
                continue;
            }
            String how;
            if (file.change() == ChangeType.DELETED) {
                how = "deleted";
            } else if (file.change() == ChangeType.RENAMED) {
                how = file.hunks().isEmpty() && !file.binary() ? "renamed" : "renamed and edited";
            } else if (file.hunks().isEmpty() && !file.binary()) {
                // A mode change alone leaves the migration's content and checksum as they were
                continue;
            } else {
                how = "edited";
            }
            HeadLines lines = HeadLines.of(file);
            int first = lines.touched().nextSetBit(1);
            notes.add(context.signal(
                    kind(),
                    Optional.empty(),
                    Optional.of(file.path()),
                    file.headPath().isPresent() && first > 0 ? OptionalInt.of(first) : OptionalInt.empty(),
                    "migration " + Quote.of(base.value()) + " exists at the merge-base and is " + how
                            + ": check whether it has run anywhere, since Flyway does not run an applied migration"
                            + " again and fails validation when its checksum or version changes"));
        }
        return notes.detection();
    }
}
