package dev.joao.skeptic.app.wiring;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.workflows.cleanup.RunDirectoryCleanup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * N12-1: the app's run-directory cleanup has the drafts sink, so deleting the run of a review that can no longer be
 * resumed discards its live drafts (F9-5, F11-1). The real context, store and cleanup bean: only git and the linter
 * are fakes.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import(WorkspaceFixture.Beans.class)
class RunDirectoryCleanupWiringTest {

    private static final int PR = 7951;

    @Autowired
    RunDirectoryCleanup cleanup;

    @Autowired
    SkepticProperties skeptic;

    @Autowired
    SubmissionSink sink;

    @Autowired
    FindingQuery findings;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    UlidGenerator ids;

    @Autowired
    DataSource dataSource;

    @Test
    void anExpiredInterruptedReviewLosesItsRunDirectoryAndItsDrafts() throws Exception {
        snapshots.save(snapshot(PR, "head", Instant.parse("2026-12-01T10:00:00Z")));
        JobId job = JobId.of(ids.next());
        Instant longAgo =
                Instant.now().minus(RunDirectoryCleanup.DEFAULT_EXPIRY).minus(Duration.ofDays(5));
        JdbcClient.create(dataSource)
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                                         created_at, started_at, finished_at)
                        VALUES (?, 'REVIEW', ?, ?, '{}', 'h', 'INTERRUPTED', 1, ?, ?, ?)
                        """)
                .params(job.value(), PR, sha("head").hex(), longAgo.toString(), longAgo.toString(), longAgo.toString())
                .update();
        Path run = Files.createDirectories(
                skeptic.runRoot().toAbsolutePath().normalize().resolve(job.value()));
        WorkspaceFixture.submit(sink, job, PR, "head", "W9", SERVICE, Side.HEAD, 5);
        assertThat(drafts()).hasSize(1);

        RunDirectoryCleanup.Swept swept = cleanup.sweep();

        assertThat(swept.deleted()).contains(run);
        assertThat(run).doesNotExist();
        assertThat(drafts()).as("the review can no longer be resumed").isEmpty();
    }

    private List<FindingView> drafts() {
        return findings.findings(PrNumber.of(PR)).stream()
                .filter(f -> f.status() == FindingStatus.DRAFT)
                .toList();
    }
}
