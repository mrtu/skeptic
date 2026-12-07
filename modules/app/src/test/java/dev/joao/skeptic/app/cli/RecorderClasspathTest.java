package dev.joao.skeptic.app.cli;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The recorder wrappers work from an installed boot jar (the APP-2 follow-up). {@code ops/install.sh} installs a
 * boot jar into a {@link FakeMac}, and the app gets the {@code skeptic.sync.recorder-classpath} the install wrote
 * into the plist. A sync then runs a skill script for real: it calls {@code gh}, which is the generated wrapper,
 * which starts {@code dev.joao.skeptic.app.RecorderMain} from the unpacked jar, which runs the fake real
 * {@code gh} and records the call. Only git is scripted.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RecorderClasspathTest.Scripted.class)
class RecorderClasspathTest {

    private static final int PR = 6201;
    private static final String HEAD = "1".repeat(40);
    private static final String BASE_TIP = "2".repeat(40);
    private static final String MERGE_BASE = "3".repeat(40);
    private static final Path ROOT = Shell.tempDir("skeptic-recorder");
    private static final Pattern RECORDER_CLASSPATH =
            Pattern.compile("<string>--skeptic\\.sync\\.recorder-classpath=([^<]+)</string>");

    private static String installedClasspath = "";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        FakeMac mac = new FakeMac();
        Result install = mac.install("--jar", BootJar.full().toString(), "--no-wait");
        if (install.exit() != 0) {
            throw new IllegalStateException("install failed: " + install);
        }
        Matcher m = RECORDER_CLASSPATH.matcher(FakeMac.read(mac.plist()));
        if (!m.find()) {
            throw new IllegalStateException("no recorder classpath in the plist");
        }
        installedClasspath = unescape(m.group(1));

        Path mainClone = ROOT.resolve("main");
        Files.createDirectories(mainClone.resolve(".git"));
        Path gh = executable(ROOT.resolve("bin/gh"), """
                #!/bin/sh
                # The real gh, as far as the recorder knows
                case " $* " in
                    *" --json "*) cat '%s' ;;
                    *) echo "# PR %d" ;;
                esac
                """.formatted(ROOT.resolve("snapshot.json"), PR));
        Files.writeString(ROOT.resolve("snapshot.json"), snapshotJson());
        executable(ROOT.resolve("skill/scripts/pr_context.sh"), """
                #!/bin/sh
                # pr_context.sh PR --no-fetch (--json --linear | --markdown): asks gh, which is the recorder
                case " $* " in
                    *" --json "*) exec gh pr view "$1" --json title,author ;;
                    *) exec gh pr view "$1" ;;
                esac
                """);

        registry.add("skeptic.sync.recorder-classpath", () -> installedClasspath);
        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.sync.gh-path", gh::toString);
        registry.add(
                "skeptic.sync.linear-path", () -> ROOT.resolve("bin/no-linear").toString());
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add("skeptic.skill-dir", () -> ROOT.resolve("skill").toString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Scripted {
        @Bean
        @Primary
        ScriptedProcessRunner recorderTestProcessRunner() {
            return new ScriptedProcessRunner()
                    .on(cmd("git", "rev-parse", "--verify", "refs/pull/" + PR + "/head"), ProcessResult.ok(HEAD + "\n"))
                    .on(
                            cmd("git", "rev-parse", "--verify", "refs/remotes/origin/master"),
                            ProcessResult.ok(BASE_TIP + "\n"))
                    .on(cmd("git", "merge-base"), ProcessResult.ok(MERGE_BASE + "\n"))
                    // The skill script runs for real, with the recorder wrappers first on PATH
                    .on(script(), RecorderClasspathTest::runForReal)
                    .on(cmd("git"), ProcessResult.ok(""));
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Test
    void theInstalledRecorderClasspathIsTheUnpackedJar() {
        String home = "home & <me> 'x'/.skeptic/app/recorder/BOOT-INF/";
        assertThat(installedClasspath).contains(home + "classes:").endsWith(home + "lib/*");
    }

    @Test
    void aSyncRecordsGhThroughTheWrapperStartedFromTheInstalledJar() throws IOException {
        Api api = new Api(mvc);
        Api.Response created = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":" + PR + "}");
        assertThat(created.status()).isEqualTo(202);
        JobId id = JobId.of(created.json().get("id").asString());

        await(
                "the sync to finish",
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        JsonNode detail = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(detail.get("status").asString())
                .as("error: %s", detail.path("error").asString(""))
                .isEqualTo("SUCCEEDED");

        // The snapshot is what the fake gh printed, through the recorder
        assertThat(api.get("/api/prs/{n}", "/api/prs/" + PR).json().get("title").asString())
                .isEqualTo("Recorded through the installed jar");
        // and the recorder wrote both calls to the replay log
        Path replay = ROOT.resolve("runs").resolve(id.value()).resolve("control/replay/gh.jsonl");
        assertThat(replay).isRegularFile();
        assertThat(Files.readAllLines(replay))
                .hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("\"pr\"", "\"view\"", "\"" + PR + "\""));
    }

    private static Predicate<ProcessSpec> script() {
        return spec -> spec.command().getFirst().endsWith("pr_context.sh");
    }

    private static ProcessResult runForReal(ProcessSpec spec) {
        try {
            // git is scripted, so the job clone the script runs in is never created
            Files.createDirectories(spec.workingDirectory());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return ProcessRunners.jdk().run(spec);
    }

    private static Path executable(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    private static String unescape(String xml) {
        return xml.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&amp;", "&");
    }

    private static String snapshotJson() {
        return """
                {"pr": %d, "title": "Recorded through the installed jar", "author": "someone", "state": "OPEN",
                 "url": "https://github.com/netspringio/netspring/pull/%d", "base_ref": "master",
                 "ci": [], "review_threads": [], "linear_ids": [], "stack": {"down": []}}
                """.formatted(PR, PR);
    }
}
