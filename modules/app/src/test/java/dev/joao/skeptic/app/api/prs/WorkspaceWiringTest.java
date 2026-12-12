package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.ADDED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GONE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * The PR workspace over the real wiring: a SYNC enqueued over HTTP records the fixture PR (only processes are
 * scripted, git is the repository in memory), a review's findings land in the store, and the workspace shows each
 * finding on a line of its file's {@code /diff}, files in the order {@code /files} lists them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, WorkspaceWiringTest.Scripted.class})
class WorkspaceWiringTest {

    private static final int PR = 7801;
    private static final Path ROOT = tempDir();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Path mainClone = ROOT.resolve("main");
        Files.createDirectories(mainClone.resolve(".git"));
        Path gh = ROOT.resolve("bin/gh");
        Files.createDirectories(gh.getParent());
        Files.writeString(gh, "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwxr-xr-x"));
        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.sync.gh-path", gh::toString);
        registry.add(
                "skeptic.sync.linear-path", () -> ROOT.resolve("bin/no-linear").toString());
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add("skeptic.skill-dir", () -> ROOT.resolve("skill").toString());
        registry.add("skeptic.review.reviews-dir", () -> ROOT.resolve("reviews").toString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Scripted {
        @Bean
        @Primary
        ScriptedProcessRunner workspaceScriptedRunner() {
            String head = sha("head").hex();
            String tip = sha("tip").hex();
            return new ScriptedProcessRunner()
                    .on(cmd("git", "fetch"), ProcessResult.ok(""))
                    .on(cmd("git", "rev-parse", "--verify", "refs/pull/" + PR + "/head"), ProcessResult.ok(head + "\n"))
                    .on(cmd("git", "rev-parse", "--verify", "refs/remotes/origin/master"), ProcessResult.ok(tip + "\n"))
                    .on(script("--markdown"), ProcessResult.ok("# PR " + PR + "\n"))
                    .on(script("--json"), ProcessResult.ok(snapshotJson()))
                    .on(cmd("git"), ProcessResult.ok(""));
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    SubmissionSink sink;

    @Autowired
    UlidGenerator ids;

    @Test
    void aSyncedPrShowsItsFindingsOnTheLinesOfItsDiff() {
        Api api = new Api(mvc);
        JobId sync = JobId.of(api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":" + PR + "}")
                .json()
                .get("id")
                .asString());
        await(
                "the sync to finish",
                () -> queue.findById(sync).orElseThrow().status().isTerminal());
        JsonNode job = api.get("/api/jobs/{id}", "/api/jobs/" + sync).json();
        assertThat(job.get("status").asString())
                .as("error: %s", job.path("error").asString(""))
                .isEqualTo(JobStatus.SUCCEEDED.name());

        JsonNode pr = api.get("/api/prs/{n}", "/api/prs/" + PR).json();
        assertThat(pr.get("head").asString()).isEqualTo(sha("head").hex());
        assertThat(pr.get("mergeBase").asString())
                .as("from git, not gh")
                .isEqualTo(sha("base").hex());

        // A review of the synced head: a removed line, a changed line, an added line, and a context line
        JobId review = JobId.of(ids.next());
        WorkspaceFixture.submit(sink, review, PR, "head", "W1", SERVICE, Side.HEAD, 21);
        WorkspaceFixture.submit(sink, review, PR, "head", "B1", SERVICE, Side.HEAD, 5);
        WorkspaceFixture.submit(sink, review, PR, "head", "S1", GONE, Side.BASE, 3);
        WorkspaceFixture.submit(sink, review, PR, "head", "N1", ADDED, Side.HEAD, 2);

        List<String> files = StreamSupport.stream(
                        api.get("/api/prs/{n}/files", "/api/prs/" + PR + "/files")
                                .json()
                                .spliterator(),
                        false)
                .map(f -> f.get("path").asString())
                .toList();
        assertThat(files).as("the diff's order").isSorted();

        List<String> placed = new ArrayList<>();
        for (JsonNode finding :
                api.get("/api/prs/{n}/findings", "/api/prs/" + PR + "/findings").json()) {
            JsonNode anchor = finding.get("anchors").get(0);
            String path = anchor.get("path").asString();
            assertThat(files).contains(path);
            JsonNode diff = api.get("/api/prs/{n}/diff", "/api/prs/" + PR + "/diff?path=" + path)
                    .json();
            String side = anchor.get("side").asString().equals("HEAD") ? "headLine" : "baseLine";
            int line = anchor.get("lines").get("start").asInt();
            JsonNode diffLine = StreamSupport.stream(diff.get("hunks").spliterator(), false)
                    .flatMap(h -> StreamSupport.stream(h.get("lines").spliterator(), false))
                    .filter(l -> l.path(side).asInt(-1) == line)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(finding.get("fileId") + " is not on a diff line"));
            placed.add(finding.get("fileId").asString() + "@" + path + ":" + line + ":"
                    + diffLine.get("kind").asString());
        }
        // Listed by severity, each on its line of the diff
        assertThat(placed)
                .containsExactly(
                        PR + "-B1@" + SERVICE + ":5:ADDED",
                        PR + "-W1@" + SERVICE + ":21:ADDED",
                        PR + "-S1@" + GONE + ":3:REMOVED",
                        PR + "-N1@" + ADDED + ":2:ADDED");

        // The review thread sync recorded sits on a line of the diff too
        JsonNode thread = api.get("/api/prs/{n}/threads", "/api/prs/" + PR + "/threads")
                .json()
                .get(0);
        assertThat(thread.get("path").asString()).isEqualTo(SERVICE);
        assertThat(thread.get("comments").get(0).get("body").asString()).isEqualTo("<b>keep</b> it");
        assertThat(thread.get("side").asString()).isEqualTo("HEAD");
        assertThat(thread.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(thread.get("originalCommit").asString())
                .isEqualTo(sha("base").hex());
        assertThat(thread.get("originalLine").asInt()).isEqualTo(21);
        assertThat(thread.get("outdated").asBoolean()).isFalse();

        // GitHub's commit for each thread, kept at sync, places it: a current thread at the head, an outdated one at
        // the commit it was written on, carried to the head as moved or lost (FIX-37)
        JsonNode page = api.get("/api/prs/{n}/annotations", "/api/prs/" + PR + "/annotations?sources=GITHUB")
                .json();
        List<String> resolved = new ArrayList<>();
        for (JsonNode item : page.get("items")) {
            JsonNode target = item.get("targets").get(0);
            JsonNode at = target.get("resolved").path("at");
            resolved.add(item.get("id").asString() + ":"
                    + target.get("ref").get("commit").asString() + ":"
                    + target.get("resolved").get("state").asString() + ":"
                    + (at.isMissingNode() ? "-" : at.get("lines").get("start").asInt()));
        }
        assertThat(resolved)
                .containsExactly(
                        "github-thread:thread-1:" + sha("head").hex() + ":CURRENT:21",
                        "github-thread:thread-3:" + sha("base").hex() + ":MOVED:23",
                        "github-thread:thread-4:" + sha("base").hex() + ":LOST:-");
    }

    private static Predicate<ProcessSpec> script(String flag) {
        return spec -> spec.command().getFirst().endsWith("pr_context.sh")
                && spec.command().contains(flag);
    }

    private static String snapshotJson() {
        return """
                {"pr": %d, "title": "Workspace sync", "author": "someone", "state": "OPEN",
                 "url": "https://github.com/netspringio/netspring/pull/%d", "base_ref": "master",
                 "ci": [], "linear_ids": [], "stack": {"down": []},
                 "review_threads": [
                   {"path": "%3$s", "line": 21, "resolved": false, "author": "reviewer", "snippet": "<b>keep</b> it",
                    "side": "RIGHT", "commit": "%4$s", "original_commit": "%5$s", "original_line": 21,
                    "outdated": false},
                   {"path": "", "resolved": true, "author": "reviewer", "snippet": "whole PR"},
                   {"path": "%3$s", "line": 21, "original_line": 21, "resolved": false, "author": "reviewer",
                    "snippet": "written on an older push", "side": "RIGHT", "commit": null,
                    "original_commit": "%5$s", "outdated": true},
                   {"path": "%6$s", "line": 3, "original_line": 3, "resolved": false, "author": "reviewer",
                    "snippet": "on a file deleted since", "side": "RIGHT", "commit": null,
                    "original_commit": "%5$s", "outdated": true}]}
                """.formatted(PR, PR, SERVICE, sha("head").hex(), sha("base").hex(), GONE);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-workspace-wiring")
                    .toAbsolutePath()
                    .toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
