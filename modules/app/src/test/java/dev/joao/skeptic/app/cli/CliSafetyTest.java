package dev.joao.skeptic.app.cli;

import static dev.joao.skeptic.app.cli.CliCommandsTest.HEAD;
import static dev.joao.skeptic.app.cli.CliCommandsTest.PR;
import static dev.joao.skeptic.app.cli.CliCommandsTest.REVIEW;
import static dev.joao.skeptic.app.cli.CliCommandsTest.SYNC;
import static dev.joao.skeptic.app.cli.StubSkeptic.endFrame;
import static dev.joao.skeptic.app.cli.StubSkeptic.job;
import static dev.joao.skeptic.app.cli.StubSkeptic.statusFrame;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.app.cli.StubSkeptic.Answer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What {@code bin/skeptic} refuses: any host but 127.0.0.1 (from the environment or the config file), proxies,
 * redirects, and control characters in anything the API returns, which PR authors and the agent can influence.
 */
class CliSafetyTest {

    /** Escape sequences, a bell, C1 CSI, line breaks, a bidi override, NUL and a lone surrogate. */
    static final String HOSTILE_JSON = "\\u001b[31mred\\u001b[0m \\u001b]0;pwned\\u0007 \\u009b2J"
            + " a\\nReview file: /etc/passwd\\r\\u2028b \\u202egnp.exe\\u0000 \\ud800 tab\\tend";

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

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "10.0.0.1", "::1", "[::1]", "127.0.0.2", "127.0.0.1.example.com", "0.0.0.0"})
    void aHostOtherThanLoopbackFromTheEnvironmentIsRefused(String host) {
        Result result = shell.env("SKEPTIC_HOST", host).skeptic("status");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("refusing to talk to").contains("only talks to 127.0.0.1");
        assertThat(app.requests()).isEmpty();
    }

    @Test
    void aHostOtherThanLoopbackFromTheConfigFileIsRefused() throws IOException {
        writeConfig("host=example.com\nport=" + app.port() + "\n");

        Result result = new Shell(shell.home()).skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("refusing to talk to example.com");
        assertThat(app.requests()).isEmpty();
    }

    @Test
    void loopbackNamedExplicitlyIsAccepted() throws IOException {
        writeConfig("host=127.0.0.1\nport=" + app.port() + "\n");

        Result result = new Shell(shell.home()).skeptic("status");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(app.requests()).hasSize(1);
    }

    @Test
    void proxySettingsAreIgnored() throws IOException {
        try (StubSkeptic proxy = new StubSkeptic()) {
            String url = "http://127.0.0.1:" + proxy.port();
            Result result = shell.env("http_proxy", url)
                    .env("HTTP_PROXY", url)
                    .env("all_proxy", url)
                    .skeptic("status");

            assertThat(result.exit()).as("%s", result).isZero();
            assertThat(proxy.requests()).isEmpty();
            assertThat(app.requests()).hasSize(1);
        }
    }

    @Test
    void redirectsAreNotFollowed() throws IOException {
        try (StubSkeptic elsewhere = new StubSkeptic()) {
            app.redirect("/api/meta", "http://127.0.0.1:" + elsewhere.port() + "/api/meta");

            Result result = shell.skeptic("status");

            assertThat(result.exit()).as("%s", result).isEqualTo(1);
            assertThat(result.err()).contains("redirect (302), not followed");
            assertThat(elsewhere.requests()).isEmpty();
        }
    }

    @Test
    void controlCharactersAreStrippedFromStreamedEvents() {
        String end = jobWithError("SUCCEEDED");
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED"))).stream(
                SYNC,
                "id:1\nevent:job-event\ndata:{\"job\":\"" + SYNC + "\",\"sequence\":1,\"at\":"
                        + "\"2026-12-07T10:00:00Z\",\"type\":\"st\\u001bage\",\"summary\":\"" + HOSTILE_JSON
                        + "\"}\n\n",
                statusFrame(end),
                endFrame(end));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertPrintable(result);
        assertThat(result.out()).contains("[31mred[0m ]0;pwned 2J a Review file: /etc/passwd  b gnp.exe  tab end");
        assertThat(result.out().lines()).noneMatch(l -> l.startsWith("Review file:"));
    }

    @Test
    void controlCharactersAreStrippedFromJobErrorsAndTheReviewFilePath() {
        CliCommandsTest.scriptSync(app, "SUCCEEDED");
        String end = jobWithError("SUCCEEDED");
        app
                .pr(PR, prWithHostilePath())
                .onEnqueue("REVIEW", Answer.json(202, job(REVIEW, "REVIEW", PR, "QUEUED")))
                .stream(REVIEW, endFrame(end.replace(SYNC, REVIEW)));

        Result result = shell.skeptic("review", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertPrintable(result);
        assertThat(result.out().lines().toList().getLast()).startsWith("Review file: /reviews/x[31mred");
    }

    @Test
    void controlCharactersAreStrippedFromTheJobList() {
        app.jobList("[" + jobWithError("FAILED") + "]");

        Result result = shell.skeptic("jobs");

        assertThat(result.exit()).as("%s", result).isZero();
        assertPrintable(result);
        assertThat(result.out().lines()).hasSize(2);
    }

    @Test
    void controlCharactersAreStrippedFromProblemDetailsAndTheVersion() {
        app.meta(Answer.json(200, "{\"name\":\"skeptic\",\"version\":\"" + HOSTILE_JSON + "\",\"features\":{}}"));
        assertPrintable(shell.skeptic("status"));

        app.onEnqueue(
                "SYNC",
                new Answer(
                        400, "application/problem+json", "{\"detail\":\"" + HOSTILE_JSON + "\"}", java.util.Map.of()));
        Result refused = shell.skeptic("sync", Integer.toString(PR));
        assertThat(refused.exit()).isEqualTo(1);
        assertPrintable(refused);
    }

    @Test
    void aJobIdThatIsNotAUlidIsNotUsed() {
        app.onEnqueue("SYNC", Answer.json(202, job("../../api/meta", "SYNC", PR, "QUEUED")));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("no valid job id");
        assertThat(app.requests("GET", "/")).isEmpty();
    }

    @Test
    void aMalformedHeadIsNotSentOn() {
        CliCommandsTest.scriptSync(app, "SUCCEEDED");
        app.pr(PR, StubSkeptic.pr(PR, "HEAD; rm -rf /", null));

        Result result = shell.skeptic("review", Integer.toString(PR));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("has no synced head");
        assertThat(app.requests("POST", "/api/jobs")).hasSize(1);
    }

    @Test
    void zeroWidthByteOrderAndTagCharactersAreStripped() {
        // U+200B zero width space, U+200D joiner, U+2060 word joiner, U+FEFF byte order mark, U+00AD soft hyphen,
        // and the tag characters U+E0041 U+E0042 that spell an invisible "AB"
        String hidden = "ad\\u200bmin\\u200d \\u2060x\\ufeffy\\u00ad z \\udb40\\udc41\\udb40\\udc42end";
        String end = jobWithError("SUCCEEDED");
        app.onEnqueue("SYNC", Answer.json(202, job(SYNC, "SYNC", PR, "QUEUED"))).stream(
                SYNC,
                "id:1\nevent:job-event\ndata:{\"job\":\"" + SYNC + "\",\"sequence\":1,\"at\":"
                        + "\"2026-12-07T10:00:00Z\",\"type\":\"stage\",\"summary\":\"" + hidden + "\"}\n\n",
                endFrame(end));

        Result result = shell.skeptic("sync", Integer.toString(PR), "--wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertPrintable(result);
        assertThat(result.out()).contains("  sync  stage  admin xy z end");
    }

    /**
     * Every character printed is printable: no C0 or C1 control but the line feed, no format character (bidi
     * controls, zero-width characters, byte order marks, tags), no surrogate, no ESC.
     */
    static void assertPrintable(Result result) {
        String all = result.all();
        for (int i = 0; i < all.length(); i++) {
            char c = all.charAt(i);
            boolean control = Character.getType(c) == Character.CONTROL && c != '\n';
            boolean bidi = (c >= '‪' && c <= '‮') || (c >= '⁦' && c <= '⁩');
            boolean separator = c == ' ' || c == ' ';
            boolean surrogate = Character.isSurrogate(c);
            boolean format = Character.getType(c) == Character.FORMAT;
            assertThat(control || bidi || separator || surrogate || format)
                    .as("U+%04X at %d in %s", (int) c, i, result)
                    .isFalse();
        }
    }

    private static String jobWithError(String status) {
        return "{\"id\":\"" + SYNC + "\",\"type\":\"SYNC\",\"pr\":" + PR + ",\"status\":\"" + status
                + "\",\"attempt\":1,\"createdAt\":\"2026-12-07T10:00:00Z\",\"error\":\"" + HOSTILE_JSON + "\"}";
    }

    private static String prWithHostilePath() {
        return "{\"number\":" + PR + ",\"title\":\"t\",\"author\":\"a\",\"url\":\"u\",\"state\":\"OPEN\","
                + "\"reviewState\":\"none\",\"head\":\"" + HEAD + "\",\"baseRef\":\"master\",\"heads\":[],"
                + "\"stackParents\":[],\"linearIds\":[],\"reviewFilePath\":\"/reviews/x" + HOSTILE_JSON + "\"}";
    }

    private void writeConfig(String text) throws IOException {
        Path config = shell.home().resolve(".skeptic/config");
        Files.createDirectories(config.getParent());
        Files.writeString(config, text);
    }
}
