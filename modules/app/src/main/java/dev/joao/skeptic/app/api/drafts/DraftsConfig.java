package dev.joao.skeptic.app.api.drafts;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import dev.joao.skeptic.findings.edits.PendingEdits;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The review drafts (UX-5) over the main clone and the reviews directory: the promoted review file is the one the
 * workspace serves ({@link WorkspaceReviewFiles}), so several files for a PR, a link or an oversized file are the
 * same 409.
 */
@Configuration(proxyBeanMethods = false)
public class DraftsConfig {

    @Bean
    ReviewDrafts reviewDrafts(
            DataSource dataSource,
            PrSnapshots snapshots,
            FindingQuery findings,
            WorkspaceReviewFiles reviewFiles,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines,
            PendingEdits pending,
            Clock clock,
            MigratedSchema migrated) {
        return FindingsModule.reviewDrafts(
                dataSource,
                snapshots,
                findings,
                pr -> reviewFiles.find(pr).map(WorkspaceReviewFiles.Read::bytes),
                AnchorService.create(git, diffs, lines),
                git,
                diffs,
                // Pending human-pass decisions count in the draft before the export (wave UXa review, UX5-4)
                pending::pending,
                clock);
    }
}
