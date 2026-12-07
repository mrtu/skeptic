package dev.joao.skeptic.app.cli;

import static dev.joao.skeptic.app.cli.StubSkeptic.JSON;
import static dev.joao.skeptic.app.cli.StubSkeptic.endFrame;
import static dev.joao.skeptic.app.cli.StubSkeptic.eventFrame;
import static dev.joao.skeptic.app.cli.StubSkeptic.job;
import static dev.joao.skeptic.app.cli.StubSkeptic.statusFrame;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.app.cli.StubSkeptic.Answer;
import dev.joao.skeptic.app.cli.StubSkeptic.Request;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * {@code bin/skeptic} commands against {@link StubSkeptic}: what each sends, with the session token on every POST,
 * and what it prints and exits with.
 */
class CliCommandsTest {

    static final int PR = 18287;
    static final String HEAD = "c".repeat(40);
    static final String SYNC = id("5");
    static final String REVIEW = id("7");

    StubSkeptic app;
    Shell shell;

    @BeforeEach
    void start() throws IOException {
        app = new StubSkeptic();
        shell = new Shell(Shell.tempDir("skeptic-cli")).port(app.port());
    }

    @AfterEach
    void stop() {
        app.close();
    }

    static String id(String tail) {
        return "01J" + "0".repeat(23 - tail.length()) + tail;
    }

    /** A sync that is enqueued, streams one event and ends with this status. */
    static void scriptSync(StubSkeptic app, String status) {
        app
                .onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")))
                .job(SYNC, job(SYNC, "SYNC", PR, status))
                .stream(
                        SYNC,
                        statusFrame(job(SYNC, "SYNC", PR, "RUNNING")),
                        eventFrame(SYNC, 1, "stage", "refs fetched"),
                        statusFrame(job(SYNC, "SYNC", PR, status)),
                        endFrame(job(SYNC, "SYNC", PR, status)));
    }

    @Test
    void statusPrintsTheVersionAndTheFeaturesThatAreOn() {
        Result result = shell.skeptic("status");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out())
                .contains("Skeptic 1.2.3 is running at http://127.0.0.1:" + app.port())
                .contains("Features: review")
                .doesNotContain("overlay");
        assertThat(app.requests()).extracting(Request::uri).containsExactly("/api/meta");
    }

    @Test
    void statusFailsWhenNothingAnswers() throws IOException {
        int free;
        try (ServerSocket socket = new ServerSocket(0)) {
            free = socket.getLocalPort();
        }
        Result result = shell.port(free).skeptic("status");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("not reachable at http://127.0.0.1:" + free);
    }

    @Test
    void statusFailsWhenSomethingElseAnswers() {
        app.meta(Answer.json(200, "{\"name\":\"splash\",\"version\":\"9\"}"));

        Result result = shell.skeptic("status");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("something other than Skeptic");
    }

    @Test
    void syncEnqueuesASyncJobAndPrintsItsId() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")));

        Result result = shell.skeptic("sync", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("sync job " + SYNC + " for PR " + PR + " queued (QUEUED)");
        List<Request> posts = app.requests("POST", "/api/jobs");
        assertThat(posts).hasSize(1);
        JsonNode body = JSON.readTree(posts.getFirst().body());
        assertThat(body.get("type").asString()).isEqualTo("SYNC");
        assertThat(body.get("pr").asInt()).isEqualTo(PR);
        // Without --base the app chooses the base branch
        assertThat(body.has("params")).isFalse();
        // Without --wait it doesn't follow the job
        assertThat(app.requests("GET", "/api/jobs/")).isEmpty();
    }

    /** F2-2: a PR stacked on another branch can be synced and reviewed from the CLI. */
    @Test
    void baseNamesTheBaseBranchOfTheSync() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")));

        assertThat(shell.skeptic("sync", Integer.toString(PR), "--base", "feature/parent-1.2")
                        .exit())
                .isZero();

        JsonNode body =
                JSON.readTree(app.requests("POST", "/api/jobs").getFirst().body());
        assertThat(body.get("params").get("baseRef").asString()).isEqualTo("feature/parent-1.2");
    }

    @Test
    void reviewPassesTheBaseBranchToItsSyncOnly() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")));

        assertThat(shell.skeptic("review", Integer.toString(PR), "--base", "feature-parent")
                        .exit())
                .isZero();

        List<Request> posts = app.requests("POST", "/api/jobs");
        JsonNode sync = JSON.readTree(posts.get(0).body());
        assertThat(sync.get("type").asString()).isEqualTo("SYNC");
        assertThat(sync.get("params").get("baseRef").asString()).isEqualTo("feature-parent");
        assertThat(JSON.readTree(posts.get(1).body()).has("params")).isFalse();
    }

    @Test
    void aDuplicateJobIsReportedAsAlreadyQueued() {
        app.onEnqueue("SYNC", Answer.json(200, job(SYNC, "SYNC", PR, "RUNNING")));

        Result result = shell.skeptic("sync", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("sync job " + SYNC + " for PR " + PR + " already queued (RUNNING)");
    }

    @Test
    void everyPostCarriesTheSessionTokenFromApiSession() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")))
                .onCancel(REVIEW, Answer.json(202, job(REVIEW, "REVIEW", PR, "CANCELLED")));

        assertThat(shell.skeptic("review", Integer.toString(PR)).exit()).isZero();
        assertThat(shell.skeptic("cancel", REVIEW).exit()).isZero();

        List<Request> sessions = app.requests("POST", "/api/session");
        assertThat(sessions).as("one token per command").hasSize(2);
        assertThat(sessions).allSatisfy(r -> assertThat(r.session()).isEmpty());
        List<Request> mutations = app.requests().stream()
                .filter(r -> r.method().equals("POST") && !r.uri().equals("/api/session"))
                .toList();
        assertThat(mutations)
                .extracting(Request::uri)
                .containsExactly("/api/jobs", "/api/jobs", "/api/jobs/" + REVIEW + "/cancel");
        assertThat(mutations).allSatisfy(r -> assertThat(r.session()).contains(app.token));
        assertThat(app.requests()).allSatisfy(r -> assertThat(r.host()).contains("127.0.0.1:" + app.port()));
    }

    @Test
    void aTokenFromTheEnvironmentReplacesApiSession() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")));

        Result result = shell.env("SKEPTIC_SESSION_TOKEN", app.token).skeptic("sync", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(app.requests("POST", "/api/session")).isEmpty();
        assertThat(app.requests("POST", "/api/jobs").getFirst().session()).contains(app.token);
    }

    @Test
    void noSessionTokenMeansNoJobAndAClearMessage() {
        app.session(new Answer(403, "text/plain", "", java.util.Map.of()));

        Result result = shell.skeptic("sync", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .contains("the app did not issue a session token (POST /api/session answered 403)")
                .contains("can't enqueue or cancel jobs");
        assertThat(app.requests("POST", "/api/jobs")).isEmpty();
    }

    @Test
    void reviewSyncsFirstThenEnqueuesTheReviewOnTheSyncedHead() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")));

        Result result = shell.skeptic("review", Integer.toString(PR), "--effort", "high");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out())
                .contains("sync job " + SYNC + " for PR " + PR + " queued")
                .contains("review job " + REVIEW + " for PR " + PR + " queued (QUEUED)");
        // Without --wait the events are not printed
        assertThat(result.out()).doesNotContain("refs fetched");

        List<Request> posts = app.requests("POST", "/api/jobs");
        assertThat(posts).hasSize(2);
        JsonNode review = JSON.readTree(posts.get(1).body());
        assertThat(review.get("type").asString()).isEqualTo("REVIEW");
        assertThat(review.get("pr").asInt()).isEqualTo(PR);
        assertThat(review.get("head").asString()).isEqualTo(HEAD);
        assertThat(review.get("params").get("effort").asString()).isEqualTo("high");

        // The review is enqueued only after the sync's stream ended
        List<String> order =
                app.requests().stream().map(r -> r.method() + " " + r.uri()).toList();
        assertThat(order.indexOf("GET /api/jobs/" + SYNC + "/events"))
                .isNotNegative()
                .isLessThan(order.lastIndexOf("POST /api/jobs"));
    }

    @Test
    void reviewWithoutEffortSendsNoParams() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")));

        assertThat(shell.skeptic("review", Integer.toString(PR)).exit()).isZero();

        JsonNode review = JSON.readTree(app.requests("POST", "/api/jobs").get(1).body());
        assertThat(review.has("params")).isFalse();
    }

    @Test
    void untilTheReviewHandlerLandsTheRefusalIsReportedClearly() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null)); // REVIEW answers 400 "No handler for REVIEW jobs yet"

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.out()).contains("sync job " + SYNC);
        assertThat(result.err())
                .contains("this app can't run reviews: it has no handler for REVIEW jobs")
                .contains("found no claude when it started")
                .contains("The app said: No handler for REVIEW jobs yet");
    }

    @Test
    void aRefusalWithoutTheNoHandlerCodeIsNotReadAsAMissingHandler() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.problem(400, "No handler for REVIEW jobs yet, says the detail"));

        Result result = shell.skeptic("review", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .contains("the app refused the review job (400)")
                .doesNotContain("found no claude");
    }

    @Test
    void otherRefusalsOfAReviewShowTheProblemDetail() {
        scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null))
                .onEnqueue("REVIEW", Answer.problem(400, "head must be a 40 character lower case hex commit SHA"));

        Result result = shell.skeptic("review", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .contains("the app refused the review job (400): head must be a 40 character")
                .doesNotContain("WF-2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "NEEDS_ATTENTION", "CANCELLED"})
    void noReviewIsEnqueuedWhenTheSyncDoesNotSucceed(String status) {
        scriptSync(app, status);

        Result result = shell.skeptic("review", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isEqualTo(status.equals("NEEDS_ATTENTION") ? 2 : 1);
        assertThat(result.err()).contains("the sync didn't succeed, so no review was enqueued");
        assertThat(app.requests("POST", "/api/jobs")).hasSize(1);
    }

    @Test
    void jobsListsTheJobsOfAPr() {
        app.jobList("[" + job(SYNC, "SYNC", PR, "SUCCEEDED") + "," + job(REVIEW, "REVIEW", PR, "FAILED", "boom") + "]");

        Result result = shell.skeptic("jobs", "--pr", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(app.requests("GET", "/api/jobs"))
                .extracting(Request::uri)
                .containsExactly("/api/jobs?limit=50&pr=" + PR);
        List<String> lines = result.out().lines().toList();
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0)).startsWith("ID").contains("TYPE", "PR", "STATUS", "CREATED", "ERROR");
        assertThat(lines.get(1)).startsWith(SYNC).contains("SYNC", "SUCCEEDED");
        assertThat(lines.get(2)).startsWith(REVIEW).contains("REVIEW", "FAILED").endsWith("boom");
    }

    @Test
    void jobsSaysSoWhenThereAreNone() {
        Result result = shell.skeptic("jobs");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).isEqualTo("No jobs\n");
        assertThat(app.requests()).extracting(Request::uri).containsExactly("/api/jobs?limit=50");
    }

    private static final String PREFLIGHT_CHECKS =
            "[{\"name\":\"network\",\"passed\":true,\"detail\":\"0 connections\"},"
                    + "{\"name\":\"ssh-read-denied\",\"passed\":%s,\"detail\":\"%s\"}]";

    @Test
    void preflightRunsTheCanaryAndExitsZeroWhenItPasses() {
        app.preflight(Answer.json(
                200,
                "{\"passed\":true,\"cliVersion\":\"2.1.322\",\"runStatus\":\"SUCCEEDED\",\"checks\":"
                        + PREFLIGHT_CHECKS.formatted("true", "denied") + "}"));

        Result result = shell.skeptic("preflight");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out())
                .contains("  ok    network  0 connections\n")
                .contains("  ok    ssh-read-denied  denied\n")
                .endsWith("Pre-flight canary passed for claude 2.1.322: reviews can run\n");
        assertThat(app.requests("POST", "/api/preflight"))
                .singleElement()
                .satisfies(r -> assertThat(r.session()).contains(app.token));
    }

    @Test
    void aFailedPreflightNamesTheFailedChecksAndExitsOne() {
        app.preflight(Answer.json(
                200,
                "{\"passed\":false,\"cliVersion\":\"2.1.322\",\"runStatus\":\"SUCCEEDED\",\"checks\":"
                        + PREFLIGHT_CHECKS.formatted("false", "no matching permission denial") + "}"));

        Result result = shell.skeptic("preflight");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.out()).contains("  FAIL  ssh-read-denied  no matching permission denial\n");
        assertThat(result.err()).contains("the pre-flight canary failed for claude 2.1.322");
    }

    @Test
    void preflightOnAnAppThatDoesNotServeItSaysTheAppIsTooOld() {
        Result result = shell.skeptic("preflight");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        // F6-5: the operation is always served, so a 404 means an older app. No inert switch is suggested
        assertThat(result.err())
                .contains("doesn't serve POST /api/preflight, so it is older than this CLI")
                .contains("ops/install.sh")
                .doesNotContain("preflight-api");
    }

    @Test
    void preflightWithoutClaudeShowsTheAppsReason() {
        app.preflight(Answer.problem(503, "claude not found (skeptic.review.claude-path or PATH)"));

        Result result = shell.skeptic("preflight");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("the pre-flight canary can't run: claude not found");
    }

    @Test
    void cancelPostsToTheJobAndPrintsItsStatus() {
        app.onCancel(REVIEW, Answer.json(202, job(REVIEW, "REVIEW", PR, "RUNNING")));

        Result result = shell.skeptic("cancel", REVIEW.toLowerCase(java.util.Locale.ROOT));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("Cancelling job " + REVIEW + " (RUNNING)");
        assertThat(app.requests("POST", "/api/jobs/"))
                .extracting(Request::uri)
                .containsExactly("/api/jobs/" + REVIEW + "/cancel");
    }

    @Test
    void cancelReportsAJobThatCannotBeCancelled() {
        app.onCancel(REVIEW, Answer.problem(409, "Job " + REVIEW + " is SUCCEEDED and can't be cancelled"));

        Result result = shell.skeptic("cancel", REVIEW);

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("job " + REVIEW + " can't be cancelled: Job " + REVIEW + " is SUCCEEDED");
    }

    @Test
    void cancelOfAnUnknownJobSaysSo() {
        Result result = shell.skeptic("cancel", SYNC);

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("no job " + SYNC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"../../api/meta", "01J", "01JXXXXXXXXXXXXXXXXXXXXXXI", "81J00000000000000000000000", ""})
    void cancelRefusesSomethingThatIsNotAJobIdBeforeAnyRequest(String id) {
        Result result = shell.skeptic("cancel", id);

        assertThat(result.exit()).as("%s", result).isEqualTo(64);
        assertThat(result.err()).contains("not a job id");
        assertThat(app.requests()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "sync abc",
                "sync 0",
                "sync -5",
                "review 1 --effort extreme",
                "sync 1 --base --upload-pack=x",
                "sync 1 --base a..b",
                "review 1 --base feature;rm",
                "jobs --limit 0",
                "jobs --pr x",
                "frobnicate",
                ""
            })
    void usageErrorsExit64NotTheNeedsAttentionCode(String args) {
        Result result = shell.skeptic(args.isEmpty() ? new String[0] : args.split(" "));

        assertThat(result.exit()).as("%s", result).isEqualTo(64);
        assertThat(result.err()).contains("usage: skeptic");
        assertThat(app.requests()).isEmpty();
    }

    @Test
    void thePortComesFromTheConfigFile() throws IOException {
        Path config = shell.home().resolve(".skeptic/config");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "# written by install.sh\nport = " + app.port() + "\n");
        Shell fromConfig = new Shell(shell.home());

        Result result = fromConfig.skeptic("status");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("http://127.0.0.1:" + app.port());
    }

    @Test
    void skepticPortWinsOverTheConfigFile() throws IOException {
        Path config = shell.home().resolve(".skeptic/config");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "port=1\n");

        Result result = shell.skeptic("status");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(app.requests()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "65536", "80a", "-1", " ", "１２３"})
    void aBadPortIsRefusedBeforeAnyRequest(String port) {
        Result result = shell.env("SKEPTIC_PORT", port).skeptic("status");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("bad port");
        assertThat(app.requests()).isEmpty();
    }
}
