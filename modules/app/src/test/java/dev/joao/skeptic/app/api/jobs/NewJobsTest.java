package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

/**
 * Params as the API stores them. REVIEW {@code context} (UX §3.5) and CARRY_FORWARD (UX §3.3, none at all). SYNC params
 * as the API stores them for {@code SyncHandler}. X1: {@code oldBase} and {@code oldHead} name the
 * previous review, so a re-review whose review file is elsewhere still records {@code rebase_check.sh}.
 */
class NewJobsTest {

    private static final String OLD_BASE = "a".repeat(40);
    private static final String OLD_HEAD = "b".repeat(40);

    @Test
    void oldBaseAndOldHeadAreKeptForTheSyncHandler() {
        EnqueueRequest request = sync(Map.of("oldBase", OLD_BASE, "oldHead", OLD_HEAD));

        assertThat(request.params())
                .isEqualTo("{\"baseRef\":\"master\",\"oldBase\":\"" + OLD_BASE + "\",\"oldHead\":\"" + OLD_HEAD
                        + "\",\"pr\":7,\"stackParents\":[]}");
    }

    @Test
    void withoutThemTheParamsNameNoPreviousReview() {
        assertThat(sync(Map.of()).params()).isEqualTo("{\"baseRef\":\"master\",\"pr\":7,\"stackParents\":[]}");
    }

    @Test
    void oneWithoutTheOtherOrAnythingButAFullShaIsRefused() {
        Map<String, Object> nullHead = new LinkedHashMap<>();
        nullHead.put("oldBase", OLD_BASE);
        nullHead.put("oldHead", null);
        for (Map<String, Object> params : List.of(
                Map.<String, Object>of("oldBase", OLD_BASE),
                Map.<String, Object>of("oldHead", OLD_HEAD),
                Map.<String, Object>of("oldBase", OLD_BASE.toUpperCase(java.util.Locale.ROOT), "oldHead", OLD_HEAD),
                Map.<String, Object>of("oldBase", OLD_BASE, "oldHead", OLD_HEAD.substring(1)),
                Map.<String, Object>of("oldBase", OLD_BASE, "oldHead", 42),
                Map.<String, Object>of("oldBase", "--upload-pack=x", "oldHead", OLD_HEAD),
                nullHead)) {
            assertThatThrownBy(() -> sync(params))
                    .as("%s", params)
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
    }

    @Test
    void aReviewContextIsStoredTrimmedWithTheOtherParamsAsGiven() {
        EnqueueRequest request = review(Map.of("context", "  Look at the retry loop first.\n", "effort", "high"));

        assertThat(request.params()).isEqualTo("{\"context\":\"Look at the retry loop first.\",\"effort\":\"high\"}");
    }

    @Test
    void aContextOfTwoThousandCharactersAfterTrimmingIsAccepted() {
        String limit = "x".repeat(2_000);
        assertThat(review(Map.of("context", "   " + limit + "\n\n")).params())
                .isEqualTo("{\"context\":\"" + limit + "\"}");
        // Characters, not UTF-16 units: 2,000 emoji are 4,000 chars in Java
        String emoji = "\uD83D\uDE00".repeat(2_000);
        assertThat(review(Map.of("context", emoji)).params()).contains(emoji);
    }

    @Test
    void aContextOverTwoThousandCharactersIsRefused() {
        assertBadRequest(() -> review(Map.of("context", "x".repeat(2_001))), "at most 2,000 characters after trimming");
        assertBadRequest(() -> review(Map.of("context", "\uD83D\uDE00".repeat(2_001))), "it has 2001");
    }

    @Test
    void aContextThatIsNotAStringIsRefused() {
        Map<String, Object> nullContext = new LinkedHashMap<>();
        nullContext.put("context", null);
        for (Map<String, Object> params : List.of(
                Map.<String, Object>of("context", 42),
                Map.<String, Object>of("context", List.of("a")),
                Map.<String, Object>of("context", Map.of("text", "a")),
                nullContext)) {
            assertBadRequest(() -> review(params), "context must be a string");
        }
    }

    @Test
    void aBlankContextIsNoContext() {
        assertThat(review(Map.of("context", " \n\t ")).params()).isEqualTo("{}");
        assertThat(review(Map.of()).params()).isEqualTo("{}");
    }

    @Test
    void aCarryForwardTakesNoParams() {
        assertThat(carryForward(7, Map.of()).params()).isEqualTo("{}");
        assertThat(carryForward(7, Map.of()).type()).isEqualTo(JobType.CARRY_FORWARD);
        assertBadRequest(() -> carryForward(7, Map.of("from", OLD_HEAD)), "takes no params");
        assertBadRequest(() -> carryForward(7, Map.of("to", OLD_HEAD, "context", "x")), "context, to");
    }

    /** FIX-24's request: the refused keys are the client's, so a refusal names a few, cut and cleaned. */
    @Test
    void aCarryForwardsRefusalNamesAFewCleanedKeysOnly() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("k".repeat(500), 1);
        params.put("<script>", 1);
        for (int i = 0; i < 20; i++) {
            params.put("p" + i, i);
        }
        assertThatThrownBy(() -> carryForward(7, params)).isInstanceOfSatisfying(ErrorResponseException.class, e -> {
            String detail = e.getBody().getDetail();
            assertThat(detail)
                    .doesNotContain("<script>")
                    .doesNotContain("k".repeat(41))
                    .contains("?script?");
            assertThat(detail).contains("and 17 more");
            assertThat(detail.length()).isLessThan(400);
        });
    }

    @Test
    void aCarryForwardNeedsAPr() {
        assertBadRequest(() -> carryForward(null, Map.of()), "needs pr");
    }

    /**
     * Wave UXa review, UX3-1 and wave UXb review, F25-7: a REVIEW posted without {@code head} (the queue screen's
     * button) was pinned to the latest head when posted, so one queued behind another review while a sync moved the
     * head paid for a review of the old head. It is left unpinned: the handler takes the latest synced head when it
     * starts, and its run records that head, which the history pairs it by. A carry forward is still pinned when
     * posted: it ends HEAD_MOVED rather than carry to a head the user did not see.
     */
    @Test
    void aReviewWithoutAHeadIsPinnedWhenItStartsAndACarryWhenPosted() {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        dev.joao.skeptic.core.model.CommitSha older = dev.joao.skeptic.core.model.CommitSha.of("1".repeat(40));
        dev.joao.skeptic.core.model.CommitSha latest = dev.joao.skeptic.core.model.CommitSha.of("2".repeat(40));
        snapshots.save(snapshot(7, older, "2026-12-01T10:00:00Z"));
        snapshots.save(snapshot(7, latest, "2026-12-02T10:00:00Z"));

        EnqueueRequest pinned =
                NewJobs.toRequest(new NewJobs.NewJob(JobType.REVIEW, 7, null, new LinkedHashMap<>()), snapshots);
        EnqueueRequest given =
                NewJobs.toRequest(new NewJobs.NewJob(JobType.REVIEW, 7, older.hex(), new LinkedHashMap<>()), snapshots);
        EnqueueRequest unsynced =
                NewJobs.toRequest(new NewJobs.NewJob(JobType.REVIEW, 8, null, new LinkedHashMap<>()), snapshots);

        assertThat(pinned.headSha()).as("pinned by the handler when it starts").isEmpty();
        assertThat(given.headSha()).as("a head given is kept").isEqualTo(older.hex());
        assertThat(NewJobs.toRequest(
                                new NewJobs.NewJob(JobType.CARRY_FORWARD, 7, null, new LinkedHashMap<>()), snapshots)
                        .headSha())
                .as("a carry forward goes to the head the user saw")
                .isEqualTo(latest.hex());
        assertThat(NewJobs.toRequest(new NewJobs.NewJob(JobType.ANALYSE, 7, null, new LinkedHashMap<>()), snapshots)
                        .headSha())
                .as("other jobs are left as posted")
                .isEmpty();
        assertThat(unsynced.headSha())
                .as("a PR never synced has no head: the handler fails it NO_SNAPSHOT")
                .isEmpty();
    }

    private static dev.joao.skeptic.core.pr.PrSnapshot snapshot(
            int n, dev.joao.skeptic.core.model.CommitSha head, String at) {
        dev.joao.skeptic.core.model.PrNumber pr = dev.joao.skeptic.core.model.PrNumber.of(n);
        dev.joao.skeptic.core.model.CommitSha base = dev.joao.skeptic.core.model.CommitSha.of("4".repeat(40));
        return new dev.joao.skeptic.core.pr.PrSnapshot(
                pr,
                "t",
                "a",
                "https://example/pull/" + n,
                "master",
                head,
                base,
                base,
                java.time.Instant.parse(at),
                new dev.joao.skeptic.core.pr.PrContext(
                        pr, "t", "a", "", "open", "master", base, List.of(), List.of(), List.of(), List.of()));
    }

    private static void assertBadRequest(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String detail) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ErrorResponseException.class, e -> {
            assertThat(e.getStatusCode().value()).isEqualTo(400);
            assertThat(e.getBody().getDetail()).contains(detail);
        });
    }

    private static EnqueueRequest review(Map<String, Object> params) {
        return NewJobs.toRequest(
                new NewJobs.NewJob(JobType.REVIEW, 7, null, new LinkedHashMap<>(params)), new InMemoryPrSnapshots());
    }

    private static EnqueueRequest carryForward(
            @org.jspecify.annotations.Nullable Integer pr, Map<String, Object> params) {
        return NewJobs.toRequest(
                new NewJobs.NewJob(JobType.CARRY_FORWARD, pr, null, new LinkedHashMap<>(params)),
                new InMemoryPrSnapshots());
    }

    private static EnqueueRequest sync(Map<String, Object> params) {
        return NewJobs.toRequest(
                new NewJobs.NewJob(JobType.SYNC, 7, null, new LinkedHashMap<>(params)), new InMemoryPrSnapshots());
    }
}
