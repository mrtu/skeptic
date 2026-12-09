package dev.joao.skeptic.app.api.diff;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GIT;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.MutableClock;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

/** The diff cache and the large-diff limit, without Spring. */
class DiffHelpersTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void oneGitDiffServesEveryRequestOfAHead() {
        List<CommitSha> heads = new ArrayList<>();
        DiffSource counting = (base, head) -> {
            heads.add(head);
            return GIT.diff(base, head);
        };
        PrDiffs diffs = new PrDiffs(counting, Clock.systemUTC());

        PrDiff first = diffs.of(snapshot(1, "head", SYNCED));
        assertThat(diffs.of(snapshot(2, "head", SYNCED)))
                .as("same commits, any PR")
                .isSameAs(first);
        assertThat(heads).hasSize(1);

        diffs.of(snapshot(1, "head2", SYNCED));
        assertThat(heads).hasSize(2);
    }

    @Test
    void theCacheKeepsTheLatestFew() {
        List<CommitSha> heads = new ArrayList<>();
        PrDiffs diffs = new PrDiffs(
                (base, head) -> {
                    heads.add(head);
                    return new PrDiff(base, head, List.of());
                },
                Clock.systemUTC());
        List<String> names = List.of("head", "head2", "tip", "other", "base");
        names.forEach(name -> diffs.of(snapshot(1, name, SYNCED)));
        assertThat(PrDiffs.CACHED).isEqualTo(4);
        assertThat(heads).hasSize(5);

        diffs.of(snapshot(1, "base", SYNCED));
        assertThat(heads).as("the newest is kept").hasSize(5);
        diffs.of(snapshot(1, "head", SYNCED));
        assertThat(heads).as("the eldest was dropped").hasSize(6);
    }

    @Test
    void aDiffGitCannotGiveIsAProblemWithACodeAndIsNotAskedForAgainAtOnce() {
        List<CommitSha> heads = new ArrayList<>();
        MutableClock clock = new MutableClock(SYNCED);
        PrDiffs diffs = new PrDiffs(
                (base, head) -> {
                    heads.add(head);
                    throw new InfrastructureException("git diff output is over the cap: a...b");
                },
                clock);

        for (int i = 0; i < 3; i++) {
            ErrorResponseException e =
                    catchThrowableOfType(ErrorResponseException.class, () -> diffs.of(snapshot(1, "head", SYNCED)));
            assertThat(e.getStatusCode().value()).isEqualTo(503);
            assertThat(e.getBody().getProperties())
                    .containsEntry("code", "DIFF_UNAVAILABLE")
                    .containsEntry("errors", List.of("git diff output is over the cap: a...b"));
        }
        assertThat(heads).as("one git diff for the three requests").hasSize(1);

        clock.advance(PrDiffs.FAILURE_KEPT);
        catchThrowableOfType(ErrorResponseException.class, () -> diffs.of(snapshot(1, "head", SYNCED)));
        assertThat(heads).as("asked again once the failure lapsed").hasSize(2);
    }

    @Test
    void aFileIsFingerprintedOncePerCommit() {
        List<String> reads = new ArrayList<>();
        GitObjects counting = (GitObjects) Proxy.newProxyInstance(
                GitObjects.class.getClassLoader(), new Class<?>[] {GitObjects.class}, (proxy, method, args) -> {
                    reads.add(method.getName());
                    try {
                        return method.invoke(GIT, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        Fingerprints fingerprints = new Fingerprints(counting);
        PrDiff diff = GIT.diff(GIT.sha("base"), GIT.sha("head"));
        FileDiff service = diff.file(RepoPath.of(WorkspaceFixture.SERVICE)).orElseThrow();
        FileDiff gone = diff.file(RepoPath.of(WorkspaceFixture.GONE)).orElseThrow();

        String first = fingerprints.of(diff, service);
        int afterFirst = reads.size();
        assertThat(afterFirst).isPositive();
        assertThat(fingerprints.of(diff, service)).isEqualTo(first).startsWith("head:");
        assertThat(reads).as("no git read for a known file").hasSize(afterFirst);

        assertThat(fingerprints.of(diff, gone)).startsWith("deleted:");
        assertThat(reads.size()).isGreaterThan(afterFirst);

        // Another head with the same content gives the same fingerprint
        PrDiff later = GIT.diff(GIT.sha("base"), GIT.sha("head2"));
        assertThat(fingerprints.of(
                        later, later.file(RepoPath.of(WorkspaceFixture.GONE)).orElseThrow()))
                .isEqualTo(fingerprints.of(diff, gone));
    }

    /** F14-2: a read that failed once (a git timeout under load) is asked again, never kept as {@code missing}. */
    @Test
    void aFileGitCouldNotReadIsNotKeptAsMissing() {
        java.util.concurrent.atomic.AtomicBoolean failing = new java.util.concurrent.atomic.AtomicBoolean(true);
        List<String> reads = new ArrayList<>();
        GitObjects flaky = (GitObjects) Proxy.newProxyInstance(
                GitObjects.class.getClassLoader(), new Class<?>[] {GitObjects.class}, (proxy, method, args) -> {
                    reads.add(method.getName());
                    if (failing.get() && method.getName().equals("blobSize")) {
                        return java.util.OptionalLong.empty();
                    }
                    if (failing.get() && method.getName().equals("blob")) {
                        return Optional.empty();
                    }
                    try {
                        return method.invoke(GIT, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        Fingerprints fingerprints = new Fingerprints(flaky);
        PrDiff diff = GIT.diff(GIT.sha("base"), GIT.sha("head"));
        FileDiff service = diff.file(RepoPath.of(WorkspaceFixture.SERVICE)).orElseThrow();

        assertThat(fingerprints.of(diff, service)).isEqualTo("head:missing");
        failing.set(false);
        String read = fingerprints.of(diff, service);
        assertThat(read).startsWith("head:").isNotEqualTo("head:missing");
        int afterRead = reads.size();
        assertThat(fingerprints.of(diff, service)).isEqualTo(read);
        assertThat(reads).as("a real fingerprint is kept").hasSize(afterRead);
    }

    @Test
    void aDiffIsTooLargePastTheLineOrByteLimit() {
        assertThat(DiffController.tooLarge(added(DiffController.MAX_CHANGED_LINES, "x")))
                .isFalse();
        assertThat(DiffController.tooLarge(added(DiffController.MAX_CHANGED_LINES + 1, "x")))
                .isTrue();

        // Few lines, but long ones: 1 MiB of text including newlines
        int perLine = 1023;
        int lines = (int) (DiffController.MAX_DIFF_TEXT_BYTES / (perLine + 1));
        assertThat(DiffController.tooLarge(added(lines, "y".repeat(perLine)))).isFalse();
        assertThat(DiffController.tooLarge(added(lines + 1, "y".repeat(perLine))))
                .isTrue();
    }

    private static FileDiff added(int count, String text) {
        List<DiffLine> lines = IntStream.rangeClosed(1, count)
                .mapToObj(i -> DiffLine.added(i, text))
                .toList();
        return new FileDiff(
                ChangeType.ADDED,
                Optional.empty(),
                Optional.of(RepoPath.of("gen.txt")),
                Optional.empty(),
                Optional.of("100644"),
                0,
                false,
                List.of(new Hunk(0, 0, 1, count, lines)));
    }
}
