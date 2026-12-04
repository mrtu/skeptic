package dev.joao.skeptic.ai.internal.replay;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the full record-and-replay cycle with pr_context.sh: runs the script with a fake gh behind the recorder,
 * records the calls, then runs again with the shim only and verifies identical output.
 *
 * <p>Tagged "skill" because it needs the user's pr_context.sh script.
 */
@Tag("skill")
final class SkillRecordingTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner processRunner = ProcessRunners.jdk();

    @Test
    void recordsAndReplaysSkillCalls() throws Exception {
        String skillDir = System.getenv("SKEPTIC_SKILL_DIR");
        if (skillDir == null || skillDir.isBlank()) {
            skillDir = System.getProperty("user.home") + "/.claude-optz/skills/code-review";
        }

        Path prContextScript = Path.of(skillDir, "scripts/pr_context.sh");
        if (!Files.exists(prContextScript)) {
            throw new AssertionError("pr_context.sh not found at: " + prContextScript);
        }

        // pr_context.sh needs a checkout whose origin names the repository. --no-fetch keeps git offline
        Path checkout = tempDir.resolve("checkout");
        Files.createDirectories(checkout);
        git(checkout, "init", "-q");
        git(checkout, "remote", "add", "origin", "https://example.invalid/netspringio/netspring.git");
        Files.createDirectories(tempDir.resolve("work/tmp"));

        // 1. A fake gh serving the pr101 payloads, the recorder in front of it, and the shim in its own dir
        Path fakeGh = createFakeGh(tempDir);
        Path recorderGh = createRecorderWrapper(tempDir, fakeGh);
        Path shimGh = createShim(tempDir);

        // 2. Record
        ProcessResult recordResult = runPrContext(prContextScript, checkout, recorderGh);
        assertThat(recordResult.exitCode())
                .as("record run stderr: %s", recordResult.stderrText())
                .isZero();
        String recordedOutput = recordResult.stdoutText();
        assertThat(recordedOutput).contains("101");

        Path ghJsonl = tempDir.resolve("control/replay/gh.jsonl");
        assertThat(ghJsonl).exists();
        List<ReplayRecord> records = ReplayRecords.read(ghJsonl);
        assertThat(records).as("recording is non-empty").isNotEmpty();
        assertThat(records.stream().filter(r -> !r.isRefused()))
                .as("the PR payload was recorded")
                .isNotEmpty();
        for (ReplayRecord record : records) {
            if (record.isRefused()) {
                assertThat(new String(record.stderr().bytes(), StandardCharsets.UTF_8))
                        .as("refused calls should be write attempts")
                        .contains("refused a non-read call");
            }
        }

        // 3. Replay with the shim only. The fake gh is not reachable, so any miss would fail the run
        Files.delete(fakeGh);
        ProcessResult replayResult = runPrContext(prContextScript, checkout, shimGh);

        assertThat(replayResult.exitCode())
                .as("replay run stderr: %s", replayResult.stderrText())
                .isEqualTo(recordResult.exitCode());
        assertThat(replayResult.stdoutText()).isEqualTo(recordedOutput);
        assertThat(tempDir.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    private ProcessResult runPrContext(Path script, Path checkout, Path gh) throws Exception {
        Map<String, String> env = new HashMap<>(System.getenv());
        env.put("SKEPTIC_RUN_DIR", tempDir.toString());
        env.put("PATH", gh.getParent() + ":" + env.get("PATH"));
        env.put("TMPDIR", tempDir.resolve("work/tmp").toString());
        env.put("FIXED_DATE", "2026-12-04");
        env.put("REVIEWS_DIR", tempDir.resolve("reviews").toString());
        return processRunner.run(ProcessSpec.of(
                        "bash",
                        script.toString(),
                        "101",
                        "--no-fetch",
                        "--markdown",
                        "--reviews-dir",
                        tempDir.resolve("reviews").toString())
                .env(env)
                .in(checkout)
                .timeout(Duration.ofSeconds(60))
                .build());
    }

    private void git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        ProcessResult result =
                processRunner.run(ProcessSpec.of(cmd.toArray(String[]::new)).build());
        assertThat(result.exitCode()).as("git %s: %s", cmd, result.stderrText()).isZero();
    }

    private Path createFakeGh(Path runDir) throws Exception {
        Path fixturesDir = findFixtures().resolve("gh/pr101");
        assertThat(fixturesDir).exists();

        // Not on PATH: only the recorder reaches it
        Path fakeGhScript = runDir.resolve("real/gh");
        Files.createDirectories(fakeGhScript.getParent());

        String script = """
                #!/bin/sh
                # Fake gh serving the pr101 payloads the way the real gh would
                F="%s"
                case "$1 $2" in
                  "auth status") echo "Logged in to github.com"; exit 0 ;;
                  "pr view") cat "$F/pr.json"; exit 0 ;;
                  "pr list")
                    dir=""; br=""
                    while [ $# -gt 0 ]; do
                      case "$1" in --base|--head) dir="${1#--}"; br="$2"; shift ;; esac
                      shift
                    done
                    name="prs_${dir}_$(printf '%%s' "$br" | tr '/:' '__')"
                    if [ -f "$F/$name.json" ]; then cat "$F/$name.json"; else echo '[]'; fi
                    exit 0 ;;
                  "api graphql")
                    echo '{"data":{"repository":{"pullRequest":{"reviewThreads":'\
                '{"nodes":[],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}}'
                    exit 0 ;;
                esac
                echo "fake-gh: unhandled: $*" >&2
                exit 1
                """.formatted(fixturesDir);

        Files.writeString(fakeGhScript, script);
        Files.setPosixFilePermissions(fakeGhScript, PosixFilePermissions.fromString("rwxr-xr-x"));
        return fakeGhScript;
    }

    private Path createRecorderWrapper(Path runDir, Path realGh) throws Exception {
        String classPath = System.getProperty("java.class.path");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();

        Path recorderScript = runDir.resolve("bin-record/gh");
        Files.createDirectories(recorderScript.getParent());

        String script = String.format("""
                #!/bin/sh
                export SKEPTIC_REAL_GH="%s"
                export SKEPTIC_RUN_DIR="%s"
                exec "%s" -cp "%s" dev.joao.skeptic.ai.internal.replay.RecorderMain gh "$@"
                """, realGh, runDir, java, classPath);

        Files.writeString(recorderScript, script);
        Files.setPosixFilePermissions(recorderScript, PosixFilePermissions.fromString("rwxr-xr-x"));
        return recorderScript;
    }

    private Path createShim(Path runDir) throws Exception {
        String shimTemplate = Files.readString(findShimTemplate());
        String shim = shimTemplate.replace("{{CLI}}", "gh");

        Path shimScript = runDir.resolve("control/bin/gh");
        Files.createDirectories(shimScript.getParent());
        Files.writeString(shimScript, shim);
        Files.setPosixFilePermissions(shimScript, PosixFilePermissions.fromString("rwxr-xr-x"));

        return shimScript;
    }

    private static Path findShimTemplate() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("modules/ai/src/main/resources/ai/replay/shim.sh");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find shim.sh template");
    }

    private static Path findFixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find fixtures directory");
    }
}
