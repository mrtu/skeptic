package dev.joao.skeptic.app.cli;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.GateHandler;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.app.security.SessionTokenFilter;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * {@code bin/skeptic} against the real app on a random port, with {@link GateHandler} as the SYNC handler and no
 * REVIEW handler, as on master until WF-2 lands: real filters, real problem details, real SSE frames.
 *
 * <p>The app doesn't serve {@code POST /api/session} yet (it is in {@code pending-operations.txt}, and the session
 * filter refuses it without a token), so these tests hand the CLI the token through {@code SKEPTIC_SESSION_TOKEN},
 * except {@link #withoutATokenTheCliSaysTheAppIssuesNone()}, which records today's behaviour. When WF-2 registers a
 * REVIEW handler or the app serves {@code /api/session}, the matching test here changes with it.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class CliAgainstAppTest {

    private static final Pattern JOB_ID = Pattern.compile("sync job ([0-9A-Z]{26}) for PR");

    @LocalServerPort
    int port;

    @Autowired
    GateHandler gates;

    @Autowired
    JobQueue queue;

    @Autowired
    PrSnapshots snapshots;

    Shell shell;

    @BeforeEach
    void setUp() {
        shell = new Shell(Shell.tempDir("skeptic-cli-app"))
                .port(port)
                .env("SKEPTIC_SESSION_TOKEN", SessionTokenFilter.getSessionToken());
    }

    @AfterEach
    void openGates() {
        gates.openAll();
        await(
                "the queue to be idle",
                () -> queue.list(JobFilter.all()).stream()
                        .allMatch(j -> j.status().isTerminal()));
        gates.closeNewGates();
    }

    @Test
    void statusReportsTheRunningApp() {
        Result result = shell.skeptic("status");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out())
                .containsPattern("^Skeptic \\S+ is running at http://127\\.0\\.0\\.1:" + port + "\n")
                .contains("Features: example");
    }

    @Test
    void syncWaitStreamsTheAppsEventsAndExitsZero() {
        gates.open(6101);

        Result result = shell.skeptic("sync", "6101", "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        String id = jobId(result);
        assertThat(result.out())
                .contains("  sync  queued  ")
                .contains("  sync  started  ")
                .contains("  sync  gate-waiting  Waiting for the test to open gate 6101\n");
        assertThat(result.out().lines().toList().getLast()).isEqualTo("sync job " + id + " SUCCEEDED");
    }

    @Test
    void aFailedSyncExitsOne() {
        gates.failOnOpen(6102);
        gates.open(6102);

        Result result = shell.skeptic("sync", "6102", "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.out()).contains("sync job " + jobId(result) + " FAILED");
    }

    @Test
    void theAppRefusesReviewsUntilTheReviewHandlerLands() {
        snapshots.save(snapshot(6103));
        gates.open(6103);

        Result result = shell.skeptic("review", "6103", "--wait", "--effort", "high");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.out()).contains("sync job " + jobId(result) + " SUCCEEDED");
        assertThat(result.err())
                .contains("this app can't run reviews yet")
                .contains("The app said: No handler for REVIEW jobs yet");
    }

    @Test
    void jobsListsAndCancelCancelsARunningSync() {
        Result queued = shell.skeptic("sync", "6104");
        assertThat(queued.exit()).as("%s", queued).isZero();
        String id = jobId(queued);
        await("the sync to start", () -> gates.started(6104));

        Result jobs = shell.skeptic("jobs", "--pr", "6104");
        assertThat(jobs.exit()).as("%s", jobs).isZero();
        assertThat(jobs.out().lines().toList()).hasSize(2);
        assertThat(jobs.out().lines().toList().get(1)).startsWith(id).contains("SYNC", "6104", "RUNNING");

        Result cancelled = shell.skeptic("cancel", id);
        assertThat(cancelled.exit()).as("%s", cancelled).isZero();
        assertThat(cancelled.out()).startsWith("Cancelling job " + id + " (");
        await("the handler to see the cancel", () -> gates.sawCancel(6104));
        await(
                "the job to end",
                () -> queue.findById(JobId.of(id)).orElseThrow().status().isTerminal());

        Result again = shell.skeptic("cancel", id);
        assertThat(again.exit()).as("%s", again).isEqualTo(1);
        assertThat(again.err()).contains("job " + id + " can't be cancelled");
    }

    @Test
    void aWrongTokenIsRefusedByTheApp() {
        Result result = shell.env("SKEPTIC_SESSION_TOKEN", "x".repeat(43)).skeptic("sync", "6105");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("the app refused the sync job (403)");
        assertThat(queue.list(JobFilter.forPr(6105))).isEmpty();
    }

    @Test
    void withoutATokenTheCliSaysTheAppIssuesNone() {
        Result result = new Shell(shell.home()).port(port).skeptic("sync", "6106");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("the app did not issue a session token (POST /api/session answered 403)");
        assertThat(queue.list(JobFilter.forPr(6106))).isEmpty();
    }

    private static String jobId(Result result) {
        Matcher m = JOB_ID.matcher(result.out());
        assertThat(m.find()).as("a job id in %s", result).isTrue();
        return m.group(1);
    }

    private static PrSnapshot snapshot(int n) {
        PrNumber pr = PrNumber.of(n);
        CommitSha head = CommitSha.of("d".repeat(40));
        CommitSha base = CommitSha.of("e".repeat(40));
        PrContext context = new PrContext(
                pr, "PR " + n, "someone", "body", "OPEN", "master", base, List.of(), List.of(), List.of(), List.of());
        return new PrSnapshot(
                pr,
                "PR " + n,
                "someone",
                "https://github.com/netspringio/netspring/pull/" + n,
                "master",
                head,
                base,
                base,
                Instant.parse("2026-12-07T10:00:00Z"),
                context);
    }
}
