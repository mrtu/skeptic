package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.git.GitModule;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A fixture repository (`fixtures/git/make-repo.sh`) as origin, a main clone of it, a fake real {@code gh} that logs
 * its calls, and a fake skill directory, for driving {@link SyncHandler} over real git.
 */
final class SyncFixture {
    static final String GITHUB_URL = "https://github.com/netspringio/netspring";

    final Path root;
    final Path origin;
    final Path main;
    final Path skillScripts;
    final Path ghLog;
    final ProcessRunner runner = ProcessRunners.jdk();
    private final JsonNode manifest;

    private SyncFixture(Path root) {
        this.root = root;
        this.origin = root.resolve("origin");
        this.main = root.resolve("main");
        this.skillScripts = root.resolve("skill/scripts");
        this.ghLog = root.resolve("gh-calls.txt");
        exec(root, "bash", fixtures().resolve("git/make-repo.sh").toString(), origin.toString());
        exec(root, "git", "clone", "-q", origin.toString(), main.toString());
        try {
            this.manifest = new ObjectMapper().readTree(Files.readString(origin.resolve("manifest.json")));
            Files.createDirectories(skillScripts);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static SyncFixture create(Path root) {
        return new SyncFixture(root);
    }

    CommitSha sha(String key) {
        return CommitSha.of(manifest.get(key).asString());
    }

    /** Points origin's {@code refs/pull/<pr>/head} at {@code sha}. */
    void movePrHead(int pr, CommitSha sha) {
        exec(origin, "git", "update-ref", "refs/pull/" + pr + "/head", sha.hex());
    }

    /**
     * Adds a commit on top of PR 101's head that plants {@code json.py} and {@code sitecustomize.py} at the repository
     * root, each writing {@code marker} when imported, and makes it the PR head. Returns the new head.
     */
    CommitSha plantHostileHead(Path marker) {
        Path work = root.resolve("hostile-work");
        exec(root, "git", "clone", "-q", origin.toString(), work.toString());
        exec(work, "git", "checkout", "-q", sha("pr101.head").hex());
        String payload = "open(" + pyString(marker.toString()) + ", 'a').write(__name__ + '\\n')\n";
        write(work.resolve("json.py"), payload);
        write(work.resolve("sitecustomize.py"), payload);
        write(work.resolve("usercustomize.py"), payload);
        exec(work, "git", "add", "json.py", "sitecustomize.py", "usercustomize.py");
        exec(
                work,
                "git",
                "-c",
                "user.name=Hostile",
                "-c",
                "user.email=hostile@example.com",
                "commit",
                "-q",
                "-m",
                "Plant modules");
        CommitSha head = CommitSha.of(exec(work, "git", "rev-parse", "HEAD").strip());
        exec(work, "git", "push", "-q", "origin", "HEAD:refs/pull/101/head");
        return head;
    }

    /** Writes an executable script into the fake skill's {@code scripts/}. */
    Path script(String name, String body) {
        Path file = skillScripts.resolve(name);
        write(file, body);
        executable(file);
        return file;
    }

    /**
     * A fake real {@code gh} that logs every call to {@link #ghLog} and serves {@code fixtures/gh/pr101}: {@code pr
     * view} (with {@code -q .baseRefName}), {@code pr list --base|--head}, {@code api graphql}, {@code auth status}.
     * Anything else, writes included, would be logged and fail.
     */
    Path fakeGh() {
        Path payloads = fixtures().resolve("gh/pr101");
        Path gh = root.resolve("real-bin/gh");
        write(gh, """
                #!/bin/sh
                printf '%%s\\n' "$*" >> %s
                F=%s
                case "$1 $2" in
                  "auth status") echo "Logged in to github.com"; exit 0 ;;
                  "pr view")
                    for arg in "$@"; do
                      if [ "$prev" = "-q" ]; then jq -r "$arg" "$F/pr.json"; exit 0; fi
                      prev="$arg"
                    done
                    cat "$F/pr.json"; exit 0 ;;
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
                    echo '{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}}'
                    exit 0 ;;
                esac
                echo "fake-gh: unhandled: $*" >&2
                exit 1
                """.formatted(shellQuote(ghLog.toString()), shellQuote(payloads.toString())));
        executable(gh);
        return gh;
    }

    SyncSettings settings(Path gh, Optional<Path> linear, Optional<Path> reviewsDir) {
        return new SyncSettings(
                gh,
                linear,
                skillScripts,
                GITHUB_URL,
                main,
                root.resolve("runs"),
                Path.of(System.getProperty("java.home"), "bin", "java"),
                System.getProperty("java.class.path"),
                TestRecorderMain.class.getName(),
                reviewsDir);
    }

    SyncHandler handler(SyncSettings settings, PrSnapshots snapshots, FactsBuilder factsBuilder, FactsStore facts) {
        GitModule git = new GitModule(runner);
        return new SyncHandler(
                git.mainClone(main, GITHUB_URL),
                git.objects(main),
                git.diffs(main),
                snapshots,
                factsBuilder,
                facts,
                runner,
                settings,
                new dev.joao.skeptic.core.testing.MutableClock());
    }

    /** A handler that stores its rebase verdicts in {@code verdicts}, stamped by {@code clock}. */
    SyncHandler handler(
            SyncSettings settings,
            PrSnapshots snapshots,
            FactsBuilder factsBuilder,
            FactsStore facts,
            dev.joao.skeptic.core.review.RebaseVerdicts verdicts,
            java.time.Clock clock) {
        GitModule git = new GitModule(runner);
        return new SyncHandler(
                git.mainClone(main, GITHUB_URL),
                git.objects(main),
                git.diffs(main),
                snapshots,
                factsBuilder,
                facts,
                runner,
                settings,
                clock,
                verdicts);
    }

    Path runDir(dev.joao.skeptic.core.job.JobId job) {
        return root.resolve("runs").resolve(job.value());
    }

    /** The JSON {@code pr_context.sh --json} prints, for a fake script. */
    static String snapshotJson(int pr, String baseRef) {
        return """
                {"pr": %d, "title": "Fixture PR", "author": "test-author", "state": "OPEN",
                 "url": "https://github.com/netspringio/netspring/pull/%d", "base_ref": "%s",
                 "ci": [{"name": "build", "conclusion": "FAILURE"}],
                 "review_threads": [{"resolved": false, "author": "r", "path": "README.txt", "line": 1, "snippet": "s"}],
                 "linear_ids": [], "stack": {"down": []}}
                """.formatted(pr, pr, baseRef);
    }

    String exec(Path dir, String... command) {
        Map<String, String> env = Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");
        ProcessResult result = runner.run(ProcessSpec.of(List.of(command))
                .in(dir)
                .env(env)
                .timeout(Duration.ofSeconds(60))
                .build());
        assertThat(result.exitCode())
                .as("%s: %s", List.of(command), result.stderrText())
                .isZero();
        return result.stdoutText();
    }

    static void write(Path file, String content) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void executable(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    static String pyString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /** Waits until {@code condition} holds. The bound only stops a broken test from hanging the build. */
    static void await(String what, BooleanSupplier condition) {
        long failAfter = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - failAfter > 0) {
                throw new AssertionError("never happened: " + what);
            }
            Thread.onSpinWait();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    /** Pids written one per line by a fake script. */
    static List<Long> pids(Path file) {
        try {
            List<Long> pids = new ArrayList<>();
            for (String line : Files.readAllLines(file)) {
                if (!line.isBlank()) {
                    pids.add(Long.parseLong(line.strip()));
                }
            }
            return pids;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path fixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/git/make-repo.sh");
            if (Files.exists(candidate)) {
                return current.resolve("fixtures");
            }
            current = current.getParent();
        }
        throw new AssertionError("fixtures not found");
    }

    static PrNumber pr(int n) {
        return PrNumber.of(n);
    }
}
