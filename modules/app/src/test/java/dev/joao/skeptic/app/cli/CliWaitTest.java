package dev.joao.skeptic.app.cli;

import static dev.joao.skeptic.app.cli.CliCommandsTest.HEAD;
import static dev.joao.skeptic.app.cli.CliCommandsTest.PR;
import static dev.joao.skeptic.app.cli.CliCommandsTest.REVIEW;
import static dev.joao.skeptic.app.cli.CliCommandsTest.SYNC;
import static dev.joao.skeptic.app.cli.CliCommandsTest.scriptSync;
import static dev.joao.skeptic.app.cli.StubSkeptic.endFrame;
import static dev.joao.skeptic.app.cli.StubSkeptic.eventFrame;
import static dev.joao.skeptic.app.cli.StubSkeptic.job;
import static dev.joao.skeptic.app.cli.StubSkeptic.statusFrame;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.app.cli.StubSkeptic.Answer;
import dev.joao.skeptic.app.cli.StubSkeptic.Request;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code --wait}: progress streamed from {@code /api/jobs/{id}/events}, one line per event, the final status mapped
 * to the exit code (0 succeeded, 2 needs attention, 1 otherwise), the review file path at the end, and the stream
 * reopened with {@code Last-Event-ID} when the app closes it early.
 */
class CliWaitTest {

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

    @Test
    void syncWaitPrintsOneLinePerEventInOrder() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED"))).stream(
                SYNC,
                statusFrame(job(SYNC, "SYNC", PR, "QUEUED")),
                eventFrame(SYNC, 1, "queued", "Queued"),
                eventFrame(SYNC, 2, "started", "Started"),
                statusFrame(job(SYNC, "SYNC", PR, "RUNNING")),
                eventFrame(SYNC, 3, "stage", "refs: fetched 2 refs"),
                // A comment is ignored
                ": keep-alive\n\n",
                eventFrame(SYNC, 4, "stage", "recording"),
                eventFrame(SYNC, 5, "succeeded", "Succeeded"),
                statusFrame(job(SYNC, "SYNC", PR, "SUCCEEDED")),
                endFrame(job(SYNC, "SYNC", PR, "SUCCEEDED")));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        List<String> events = result.out()
                .lines()
                .filter(l -> l.matches("^\\d\\d:\\d\\d:\\d\\d  sync  [a-z]+  .*"))
                .map(l -> l.substring(10))
                .toList();
        assertThat(events)
                .containsExactly(
                        "sync  queued  Queued",
                        "sync  started  Started",
                        "sync  stage  refs: fetched 2 refs",
                        "sync  stage  recording",
                        "sync  succeeded  Succeeded");
        List<String> statuses = result.out()
                .lines()
                .filter(l -> l.matches("^\\d\\d:\\d\\d:\\d\\d  sync  [A-Z_]+$"))
                .map(l -> l.substring(16))
                .toList();
        assertThat(statuses).containsExactly("QUEUED", "RUNNING", "SUCCEEDED");
        assertThat(result.out().lines().toList().getLast()).isEqualTo("sync job " + SYNC + " SUCCEEDED");
        assertThat(app.requests("GET", "/api/jobs/" + SYNC + "/events")).hasSize(1);
    }

    @Test
    void multiLineDataIsOneEvent() {
        String data = StubSkeptic.event(SYNC, 1, "stage", "one");
        int at = data.indexOf(",\"sequence\"");
        String split = data.substring(0, at) + "\ndata:" + data.substring(at);
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED"))).stream(
                SYNC,
                "id:1\r\nevent:job-event\r\ndata: " + split.replace("\n", "\r\n") + "\r\n\r\n",
                endFrame(job(SYNC, "SYNC", PR, "SUCCEEDED")));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("  sync  stage  one\n");
    }

    @ParameterizedTest
    @CsvSource({
        "SUCCEEDED, 0",
        "NEEDS_ATTENTION, 2",
        "FAILED, 1",
        "ABORTED, 1",
        "CANCELLED, 1",
        "INTERRUPTED, 1",
        "BUDGET_EXCEEDED, 1"
    })
    void syncWaitMapsTheFinalStatusToTheExitCode(String status, int exit) {
        scriptSync(app, status);

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(exit);
        assertThat(result.out()).contains("sync job " + SYNC + " " + status);
    }

    @ParameterizedTest
    @CsvSource({
        "SUCCEEDED, 0",
        "NEEDS_ATTENTION, 2",
        "FAILED, 1",
        "ABORTED, 1",
        "CANCELLED, 1",
        "INTERRUPTED, 1",
        "BUDGET_EXCEEDED, 1"
    })
    void reviewWaitMapsTheFinalStatusToTheExitCode(String status, int exit) {
        scriptReview(status, Optional.of("lint failed after repair"));

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(exit);
        assertThat(result.out()).contains("review job " + REVIEW + " " + status);
        if (status.equals("SUCCEEDED")) {
            assertThat(result.out().lines().toList().getLast()).isEqualTo("Review file: /reviews/" + PR + "-review.md");
        } else {
            assertThat(result.out()).doesNotContain("Review file:");
            assertThat(result.out()).contains("review job " + REVIEW + " " + status + ": lint failed after repair");
        }
    }

    @Test
    void reviewWaitStreamsTheSyncThenTheReview() {
        scriptReview("SUCCEEDED", Optional.empty());

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait", "--effort", "xhigh");

        assertThat(result.exit()).as("%s", result).isZero();
        List<String> lines = result.out().lines().toList();
        int syncEvent = indexOf(lines, "  sync  stage  refs fetched");
        int syncDone = lines.indexOf("sync job " + SYNC + " SUCCEEDED");
        int reviewQueued = indexOf(lines, "review job " + REVIEW + " for PR " + PR + " queued");
        int reviewEvent = indexOf(lines, "  review  tool  Read src/A.java");
        int reviewDone = lines.indexOf("review job " + REVIEW + " SUCCEEDED");
        assertThat(List.of(syncEvent, syncDone, reviewQueued, reviewEvent, reviewDone))
                .doesNotContain(-1)
                .isSorted();
        assertThat(lines.getLast()).isEqualTo("Review file: /reviews/" + PR + "-review.md");
    }

    @Test
    void aSucceededReviewWithoutAFileSaysSo() {
        scriptReview("SUCCEEDED", Optional.empty());
        app.pr(PR, StubSkeptic.pr(PR, HEAD, null));

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.err()).contains("the review succeeded but GET /api/prs/" + PR + " has no reviewFilePath");
    }

    @Test
    void aStreamThatAnswers503WhileTheAppRestartsIsRetried() {
        String done = job(SYNC, "SYNC", PR, "SUCCEEDED");
        app
                .onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")))
                .job(SYNC, job(SYNC, "SYNC", PR, "RUNNING"))
                .refuseStream(SYNC, Answer.problem(503, "starting"))
                .refuseStream(SYNC, Answer.problem(503, "starting"))
                .stream(SYNC, eventFrame(SYNC, 1, "stage", "after the restart"), endFrame(done));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("  sync  stage  after the restart");
        assertThat(app.requests("GET", "/api/jobs/" + SYNC + "/events")).hasSize(3);
    }

    @Test
    void aStreamRefusedOtherwiseIsNotRetried() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")))
                .job(SYNC, job(SYNC, "SYNC", PR, "RUNNING"))
                .refuseStream(SYNC, Answer.problem(500, "broken"));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("the app refused the event stream (500)");
        assertThat(app.requests("GET", "/api/jobs/" + SYNC + "/events")).hasSize(1);
    }

    @ParameterizedTest(name = "SKEPTIC_STREAM_IDLE={0}")
    @ValueSource(strings = {"abc", "-5", "0", "nan", "1e9"})
    void aBadStreamIdleIsACleanError(String value) {
        Result result = shell.env("SKEPTIC_STREAM_IDLE", value).skeptic("status");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .startsWith("skeptic: SKEPTIC_STREAM_IDLE must be a number of seconds")
                .doesNotContain("Traceback");
        assertThat(app.requests()).isEmpty();
    }

    @Test
    void aStreamThatClosesEarlyIsReopenedAfterTheLastEventSeen() {
        String running = job(SYNC, "SYNC", PR, "RUNNING");
        app
                .onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")))
                .job(SYNC, running)
                // The first connection closes after two events, like the app after 30 minutes
                .stream(
                        SYNC,
                        statusFrame(running),
                        eventFrame(SYNC, 1, "stage", "first"),
                        eventFrame(SYNC, 2, "stage", "second"))
                .stream(
                        SYNC,
                        statusFrame(running),
                        eventFrame(SYNC, 3, "stage", "third"),
                        statusFrame(job(SYNC, "SYNC", PR, "SUCCEEDED")),
                        endFrame(job(SYNC, "SYNC", PR, "SUCCEEDED")));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        List<Request> streams = app.requests("GET", "/api/jobs/" + SYNC + "/events");
        assertThat(streams).extracting(Request::lastEventId).containsExactly(Optional.empty(), Optional.of("2"));
        assertThat(result.out().lines().filter(l -> l.contains("  sync  stage  ")))
                .extracting(l -> l.substring(l.lastIndexOf("  ") + 2))
                .containsExactly("first", "second", "third");
        // RUNNING is printed once, though both connections sent it
        assertThat(result.out().lines().filter(l -> l.endsWith("  sync  RUNNING")))
                .hasSize(1);
    }

    @Test
    void aStreamThatClosesAfterTheJobEndedFinishesWithTheJobStatus() {
        app
                .onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")))
                .job(SYNC, job(SYNC, "SYNC", PR, "NEEDS_ATTENTION", "head moved"))
                .stream(SYNC, eventFrame(SYNC, 1, "stage", "first"))
                .stream(SYNC, eventFrame(SYNC, 2, "stage", "late"));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(2);
        assertThat(result.out())
                .contains("  sync  stage  first")
                .contains("  sync  stage  late")
                .contains("sync job " + SYNC + " NEEDS_ATTENTION: head moved");
    }

    @Test
    void anUnknownJobStreamIsAnError() {
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED")));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("no job " + SYNC);
    }

    @Test
    void pipedOutputHasNoAnsiEscapes() {
        scriptReview("NEEDS_ATTENTION", Optional.of("lint"));

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(2);
        assertThat(result.all()).doesNotContain("\u001b");
    }

    @Test
    void aTerminalGetsColouredStatuses() {
        scriptSync(app, "SUCCEEDED");

        Result result = shell.run(List.of(
                "python3",
                Shell.REPO
                        .resolve("modules/app/src/test/resources/cli/pty-run.py")
                        .toString(),
                Shell.REPO.resolve("bin/skeptic").toString(),
                "sync",
                Integer.toString(PR),
                "--wait"));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("\u001b[32mSUCCEEDED\u001b[0m");
    }

    @Test
    void noColourWhenNoColorIsSetEvenOnATerminal() {
        scriptSync(app, "SUCCEEDED");

        Result result = shell.env("NO_COLOR", "1")
                .run(List.of(
                        "python3",
                        Shell.REPO
                                .resolve("modules/app/src/test/resources/cli/pty-run.py")
                                .toString(),
                        Shell.REPO.resolve("bin/skeptic").toString(),
                        "sync",
                        Integer.toString(PR),
                        "--wait"));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("SUCCEEDED").doesNotContain("\u001b");
    }

    /** A successful sync, then a review that ends with this status. */
    private void scriptReview(String status, Optional<String> error) {
        scriptSync(app, "SUCCEEDED");
        String end = job(REVIEW, "REVIEW", PR, status, error.orElse(null));
        app
                .pr(PR, StubSkeptic.pr(PR, HEAD, "/reviews/" + PR + "-review.md"))
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")))
                .job(REVIEW, end)
                .stream(
                        REVIEW,
                        statusFrame(job(REVIEW, "REVIEW", PR, "RUNNING")),
                        eventFrame(REVIEW, 1, "tool", "Read src/A.java"),
                        statusFrame(end),
                        endFrame(end));
    }

    private static int indexOf(List<String> lines, String fragment) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }
}
