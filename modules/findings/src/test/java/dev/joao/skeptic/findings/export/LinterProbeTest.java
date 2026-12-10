package dev.joao.skeptic.findings.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The linter capability probe (wave M2b review, W-1). */
class LinterProbeTest {
    @TempDir
    Path dir;

    /** Fails any file with a human pass entry, as review_lint.py does before SKL-2. Records what it was given. */
    private static final class BeforeSkl2 implements ExportLint {
        final List<String> seen = new ArrayList<>();

        @Override
        public LintResult lint(
                Path file,
                dev.joao.skeptic.core.model.PrNumber pr,
                java.time.LocalDate skill,
                java.util.Optional<Path> previous) {
            String text = read(file);
            seen.add(text);
            if (text.contains("- human pass @")) {
                return LintResult.failed(
                        List.of(LintViolation.of("R020", 1, "unknown log entry kind 'human pass'")), "R020");
            }
            return new DocumentedRulesLint().lint(file, pr, skill, previous);
        }
    }

    private Path script(String content) {
        try {
            return Files.writeString(dir.resolve("review_lint.py"), content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void aLinterThatAcceptsTheKindIsAccepted() {
        DocumentedRulesLint lint = new DocumentedRulesLint();
        LinterProbe probe = FindingsModule.linterProbe(lint, script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.ACCEPTED);
        assertThat(result.accepted()).isTrue();
        // The base first, then the base with a human pass entry, written as an export writes it
        assertThat(lint.seen).hasSize(2);
        assertThat(lint.seen.get(0)).doesNotContain("human pass");
        assertThat(lint.seen.get(1)).contains("### 2026-01-03 - human pass @ `1111111111` (skill 2026-01-01)");
    }

    @Test
    void aLinterThatRejectsTheKindIsRejectedWithItsErrors() {
        LinterProbe probe = FindingsModule.linterProbe(new BeforeSkl2(), script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.REJECTED);
        assertThat(result.accepted()).isFalse();
        assertThat(result.detail()).contains("R020: unknown log entry kind 'human pass'");
    }

    @Test
    void theAnswerIsCachedByTheScriptsHashAndAnEditedScriptIsProbedAgain() throws IOException {
        BeforeSkl2 lint = new BeforeSkl2();
        Path script = script("v1");
        LinterProbe probe = FindingsModule.linterProbe(lint, script);

        LinterProbe.HumanPass first = probe.humanPass();
        LinterProbe.HumanPass second = probe.humanPass();
        assertThat(second).isEqualTo(first);
        assertThat(lint.seen).hasSize(2);

        Files.writeString(script, "v2, after SKL-2");
        LinterProbe.HumanPass third = probe.humanPass();
        assertThat(lint.seen).hasSize(4);
        assertThat(third.scriptSha256()).isNotEqualTo(first.scriptSha256());
    }

    @Test
    void aLinterThatCannotRunIsUnknownAndProbedAgainNextTime() {
        int[] calls = {0};
        ExportLint broken = (file, pr, skill, previous) -> {
            calls[0]++;
            return LintResult.linterError("python3 not found");
        };
        LinterProbe probe = FindingsModule.linterProbe(broken, script("v1"));

        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(probe.humanPass().detail()).contains("python3 not found");
        assertThat(calls[0]).isEqualTo(2);
    }

    @Test
    void aLinterThatFailsTheProbesOwnBaseProvesNothing() {
        ExportLint failsEverything =
                (file, pr, skill, previous) -> LintResult.failed(List.of(LintViolation.of("R001", 1, "no")), "no");
        LinterProbe probe = FindingsModule.linterProbe(failsEverything, script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(result.detail()).contains("without a human pass entry");
    }

    @Test
    void aMissingScriptIsUnknown() {
        LinterProbe probe = FindingsModule.linterProbe(new DocumentedRulesLint(), dir.resolve("missing.py"));

        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // F13-4: the probe the app shares, which runs off the caller's thread

    private Path skill() {
        try {
            Path scripts = Files.createDirectories(dir.resolve("skill/scripts"));
            Files.writeString(scripts.resolve("review_lint.py"), "v1");
            Files.writeString(scripts.resolve("lint_rules.py"), "rules v1");
            return dir.resolve("skill");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Runs each task on a new daemon thread. */
    private static final java.util.concurrent.Executor THREADS =
            task -> Thread.ofPlatform().daemon().start(task);

    private static final java.time.Duration WAIT = java.time.Duration.ofSeconds(10);

    @Test
    void anUnknownAnswerIsKeptForAMinute() {
        int[] calls = {0};
        ExportLint broken = (file, pr, skill, previous) -> {
            calls[0]++;
            return LintResult.linterError("timed out after 30 s");
        };
        var clock = new dev.joao.skeptic.core.testing.MutableClock();
        LinterProbe probe = FindingsModule.linterProbe(broken, skill(), clock, Runnable::run);

        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        clock.advance(java.time.Duration.ofSeconds(59));
        assertThat(probe.humanPass().detail()).contains("timed out after 30 s");
        assertThat(calls[0]).isEqualTo(1);

        clock.advance(java.time.Duration.ofSeconds(2));
        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(calls[0]).isEqualTo(2);
    }

    @Test
    void callersNeverWaitForTheLinterTheyGetTheLastAnswerOrUnknown() throws Exception {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint slow = (file, pr, skill, previous) -> {
            runs.incrementAndGet();
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return rules.lint(file, pr, skill, previous);
        };
        Path skill = skill();
        LinterProbe probe =
                FindingsModule.linterProbe(slow, skill, new dev.joao.skeptic.core.testing.MutableClock(), THREADS);

        LinterProbe.HumanPass first = probe.humanPass();
        assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        LinterProbe.HumanPass second = probe.humanPass();

        assertThat(first.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(first.detail()).contains("being probed");
        assertThat(second.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(runs.get()).as("one probe at a time").isEqualTo(1);

        release.countDown();
        LinterProbe.HumanPass answered = probe.humanPass(WAIT);
        assertThat(answered.support()).isEqualTo(LinterProbe.Support.ACCEPTED);
        assertThat(probe.humanPass()).isEqualTo(answered);
        assertThat(runs.get()).isEqualTo(2);
    }

    @Test
    void theAnswerIsKeyedOnEveryFileOfTheScriptsDirectory() throws IOException {
        BeforeSkl2 lint = new BeforeSkl2();
        Path skill = skill();
        LinterProbe probe = FindingsModule.linterProbe(
                lint, skill, new dev.joao.skeptic.core.testing.MutableClock(), Runnable::run);

        LinterProbe.HumanPass first = probe.humanPass();
        assertThat(probe.humanPass()).isEqualTo(first);
        assertThat(lint.seen).hasSize(2);

        // The linter imports its rules from another file of the skill: an edit there is a new linter
        Files.writeString(skill.resolve("scripts/lint_rules.py"), "rules v2, after SKL-2");
        LinterProbe.HumanPass second = probe.humanPass();

        assertThat(lint.seen).hasSize(4);
        assertThat(second.scriptSha256()).isNotEqualTo(first.scriptSha256());
    }

    @Test
    void aRejectionKeepsTheLintErrorsForTheGate() {
        LinterProbe probe = FindingsModule.linterProbe(
                new BeforeSkl2(), skill(), new dev.joao.skeptic.core.testing.MutableClock(), Runnable::run);

        LinterProbe.HumanPass result = probe.humanPass(WAIT);

        assertThat(result.support()).isEqualTo(LinterProbe.Support.REJECTED);
        assertThat(result.errors()).containsExactly("R020: unknown log entry kind 'human pass'");
    }

    @Test
    void aJobsWaitProbesAgainRatherThanTakeAKeptUnknown() {
        // Wave M3 review, F16-5: a review started within a minute of a failed probe would skip its export
        int[] calls = {0};
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint flaky = (file, pr, skill, previous) -> {
            calls[0]++;
            return calls[0] == 1
                    ? LintResult.linterError("timed out after 30 s")
                    : rules.lint(file, pr, skill, previous);
        };
        LinterProbe probe = FindingsModule.linterProbe(
                flaky, skill(), new dev.joao.skeptic.core.testing.MutableClock(), Runnable::run);
        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(probe.humanPass().support()).as("kept for a request").isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(calls[0]).isEqualTo(1);

        assertThat(probe.humanPass(WAIT).support()).isEqualTo(LinterProbe.Support.ACCEPTED);
        assertThat(calls[0]).isEqualTo(3);
    }

    @Test
    void anErrorInTheProbeStillAnswersItsWaitersAndTheNextWaitProbesAgain() {
        // Wave M3 review, F16-5: an Error left the key "being probed" until the scripts changed
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint once = (file, pr, skill, previous) -> {
            if (calls.incrementAndGet() == 1) {
                throw new java.util.ServiceConfigurationError("the lint adapter could not load");
            }
            return rules.lint(file, pr, skill, previous);
        };
        java.util.concurrent.Executor quiet = task -> Thread.ofPlatform()
                .daemon()
                .uncaughtExceptionHandler((t, e) -> {})
                .start(task);
        LinterProbe probe =
                FindingsModule.linterProbe(once, skill(), new dev.joao.skeptic.core.testing.MutableClock(), quiet);

        long start = System.nanoTime();
        LinterProbe.HumanPass failed = probe.humanPass(WAIT);
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).isLessThan(WAIT);
        assertThat(failed.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(failed.detail()).doesNotContain("being probed");

        assertThat(probe.humanPass(WAIT).support()).isEqualTo(LinterProbe.Support.ACCEPTED);
    }

    @Test
    void aRejectedExecutorNeverRunsTheProbeOnTheCallersThread() {
        // Wave M3 review, F16-5: the caller is a request thread, which must never wait for the linter
        List<Thread> ranOn = new java.util.concurrent.CopyOnWriteArrayList<>();
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint recording = (file, pr, skill, previous) -> {
            ranOn.add(Thread.currentThread());
            return rules.lint(file, pr, skill, previous);
        };
        java.util.concurrent.Executor shutDown = task -> {
            throw new java.util.concurrent.RejectedExecutionException("shut down");
        };
        LinterProbe probe = FindingsModule.linterProbe(
                recording, skill(), new dev.joao.skeptic.core.testing.MutableClock(), shutDown);

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(result.detail()).contains("could not be started");
        assertThat(ranOn).isEmpty();
    }

    @Test
    void anyExceptionFromTheExecutorAnswersUnknownAndFreesTheKey() {
        // Wave M3b review, smaller: not only a rejection. Before, the exception left the key "being probed" for good
        List<Thread> ranOn = new java.util.concurrent.CopyOnWriteArrayList<>();
        DocumentedRulesLint rules = new DocumentedRulesLint();
        ExportLint recording = (file, pr, skill, previous) -> {
            ranOn.add(Thread.currentThread());
            return rules.lint(file, pr, skill, previous);
        };
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.Executor failsOnce = task -> {
            if (calls.getAndIncrement() == 0) {
                throw new IllegalStateException("broken");
            }
            task.run();
        };
        LinterProbe probe = FindingsModule.linterProbe(
                recording, skill(), new dev.joao.skeptic.core.testing.MutableClock(), failsOnce);

        LinterProbe.HumanPass first = probe.humanPass();

        assertThat(first.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(first.detail()).contains("could not be started").contains("broken");
        assertThat(ranOn).isEmpty();
        assertThat(probe.humanPass(WAIT).support())
                .as("the next wait probes")
                .isNotEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(ranOn).isNotEmpty();
    }

    @Test
    void aSkillWithoutTheLinterIsUnknown() throws IOException {
        Path skill = skill();
        Files.delete(skill.resolve("scripts/review_lint.py"));
        LinterProbe probe = FindingsModule.linterProbe(
                new DocumentedRulesLint(), skill, new dev.joao.skeptic.core.testing.MutableClock(), Runnable::run);

        assertThat(probe.humanPass(WAIT).support()).isEqualTo(LinterProbe.Support.UNKNOWN);
    }
}
