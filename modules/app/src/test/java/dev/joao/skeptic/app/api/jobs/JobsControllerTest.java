package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;

/**
 * The jobs controller over a queue whose answers a test sets (review of wave 2b, J3 and J4): 200 or 202 is what the
 * queue says, not a before-and-after read, and the detail reads only the latest events.
 */
class JobsControllerTest {
    private static final JobId ID = JobId.of("01J00000000000000000000001");

    private final FakeJobs fake = new FakeJobs();
    private final JobsController controller = new JobsController(
            fake.queue,
            fake.events,
            JobHandlers.of(List.of(new JobHandlers.Registration(JobType.ANALYSE, new NoOp()))),
            new InMemoryPrSnapshots(),
            new dev.joao.skeptic.app.api.prs.PrHeads(new InMemoryPrSnapshots()),
            new dev.joao.skeptic.core.testing.InMemoryCodeFacts());

    private static final String PINNED = "1".repeat(40);
    private static final String INDEXED = "2".repeat(40);
    private static final String NOWHERE = "3".repeat(40);

    /** A controller with an INDEX handler, over PR 7 synced at {@link #PINNED} and an index run of {@link #INDEXED}. */
    private JobsController indexing() {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        dev.joao.skeptic.core.model.CommitSha head = dev.joao.skeptic.core.model.CommitSha.of(PINNED);
        dev.joao.skeptic.core.model.CommitSha base = dev.joao.skeptic.core.model.CommitSha.of("4".repeat(40));
        dev.joao.skeptic.core.model.PrNumber pr = dev.joao.skeptic.core.model.PrNumber.of(7);
        snapshots.save(new dev.joao.skeptic.core.pr.PrSnapshot(
                pr,
                "t",
                "a",
                "https://example/pull/7",
                "master",
                head,
                base,
                base,
                java.time.Instant.EPOCH,
                new dev.joao.skeptic.core.pr.PrContext(
                        pr, "t", "a", "", "open", "master", base, List.of(), List.of(), List.of(), List.of())));
        dev.joao.skeptic.core.testing.InMemoryCodeFacts facts = new dev.joao.skeptic.core.testing.InMemoryCodeFacts();
        facts.at(dev.joao.skeptic.core.model.CommitSha.of(INDEXED)).type("x.A", "A.java", 1, 2);
        return new JobsController(
                fake.queue,
                fake.events,
                JobHandlers.of(List.of(new JobHandlers.Registration(JobType.INDEX, new NoOp()))),
                snapshots,
                new dev.joao.skeptic.app.api.prs.PrHeads(snapshots),
                facts);
    }

    private static NewJobs.NewJob index(String head) {
        return new NewJobs.NewJob(JobType.INDEX, null, head, Map.of());
    }

    /**
     * Wave M3b review, N21-4: an INDEX job was taken for any 40-hex commit, each an export and a child JVM, though the
     * code endpoints read only pinned commits. It needs a head a synced PR pinned, or one with an index run.
     */
    @Test
    void anIndexJobNeedsAHeadAPrPinnedOrOneWithAnIndexRun() {
        JobsController controller = indexing();
        fake.submit =
                request -> new Enqueued(fake.put(FakeJobs.job(ID.value(), JobType.INDEX, 1, JobStatus.QUEUED)), true);

        assertThatThrownBy(() -> controller.create(index(NOWHERE)))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "INDEX_NOT_PINNED");
                });
        assertThatThrownBy(() -> controller.create(index(null)))
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(controller.create(index(PINNED)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(controller.create(index("4".repeat(40))).getStatusCode())
                .as("the merge-base the PR pinned")
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(controller.create(index(INDEXED)).getStatusCode())
                .as("master's tip, indexed by the nightly")
                .isEqualTo(HttpStatus.ACCEPTED);
    }

    /** N21-4: queued INDEX jobs are capped, so a page that holds the token cannot queue them without end. */
    @Test
    void queuedIndexJobsAreCapped() {
        JobsController controller = indexing();
        java.util.concurrent.atomic.AtomicInteger made = new java.util.concurrent.atomic.AtomicInteger();
        fake.submit = request -> new Enqueued(
                fake.put(FakeJobs.job(
                        "01J000000000000000000000%02d".formatted(made.getAndIncrement()),
                        JobType.INDEX,
                        1,
                        JobStatus.QUEUED)),
                true);
        for (int i = 0; i < JobsController.MAX_QUEUED_INDEX; i++) {
            assertThat(controller.create(indexWith(PINNED, i)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }

        assertThatThrownBy(() -> controller.create(indexWith(PINNED, 99)))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "INDEX_QUEUE_FULL");
                });
        fake.status(JobId.of("01J00000000000000000000000"), JobStatus.SUCCEEDED);
        assertThat(controller.create(indexWith(PINNED, 99)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    private static NewJobs.NewJob indexWith(String head, int n) {
        return new NewJobs.NewJob(JobType.INDEX, null, head, Map.of("n", n));
    }

    /**
     * Wave UXa review, F22-3: the cap counted every queued INDEX job, so a backlog the syncs and the nightly queued
     * refused "Index again" until it drained. Only jobs this API queued count.
     */
    @Test
    void indexJobsTheSchedulerQueuedDoNotCountAgainstTheCap() {
        JobsController controller = indexing();
        for (int i = 0; i < JobsController.MAX_QUEUED_INDEX + 5; i++) {
            fake.put(FakeJobs.job("01J000000000000000000001%02d".formatted(i), JobType.INDEX, 1, JobStatus.QUEUED));
        }
        fake.submit =
                request -> new Enqueued(fake.put(FakeJobs.job(ID.value(), JobType.INDEX, 1, JobStatus.QUEUED)), true);

        assertThat(controller.create(index(PINNED)).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    /**
     * Wave UXa review, F22 smaller: the index state of an unpinned head was read outside the code endpoints' advice,
     * so a busy index made the post a 500. It is a 503 {@code INDEX_BUSY}, as on the code endpoints.
     */
    @Test
    void anUnpinnedHeadOnABusyIndexIsA503() {
        dev.joao.skeptic.core.code.CodeFacts busy =
                (dev.joao.skeptic.core.code.CodeFacts) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {dev.joao.skeptic.core.code.CodeFacts.class},
                        (proxy, method, args) -> {
                            throw new dev.joao.skeptic.core.code.IndexBusyException(
                                    "every reader is busy", new RuntimeException());
                        });
        JobsController controller = new JobsController(
                fake.queue,
                fake.events,
                JobHandlers.of(List.of(new JobHandlers.Registration(JobType.INDEX, new NoOp()))),
                new InMemoryPrSnapshots(),
                new dev.joao.skeptic.app.api.prs.PrHeads(new InMemoryPrSnapshots()),
                busy);

        assertThatThrownBy(() -> controller.create(index(NOWHERE)))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "INDEX_BUSY");
                });
    }

    /** F22-3: the count and the submit are one step, so parallel posts never queue more than the cap. */
    @Test
    void parallelIndexPostsNeverQueueMoreThanTheCap() throws Exception {
        JobsController controller = indexing();
        java.util.concurrent.atomic.AtomicInteger made = new java.util.concurrent.atomic.AtomicInteger();
        fake.submit = request -> {
            // A slow submit widens the window between a count and the job it lets in
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Enqueued(
                    fake.put(FakeJobs.job(
                            "01J00000000000000000000%03d".formatted(made.getAndIncrement()),
                            JobType.INDEX,
                            1,
                            JobStatus.QUEUED)),
                    true);
        };
        int posts = JobsController.MAX_QUEUED_INDEX * 3;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger accepted = new java.util.concurrent.atomic.AtomicInteger();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < posts; i++) {
                int n = i;
                pool.submit(() -> {
                    start.await();
                    try {
                        controller.create(indexWith(PINNED, n));
                        accepted.incrementAndGet();
                    } catch (ErrorResponseException refused) {
                        // the cap
                    }
                    return null;
                });
            }
            start.countDown();
        }

        assertThat(accepted.get()).isEqualTo(JobsController.MAX_QUEUED_INDEX);
    }

    @Test
    void anIdenticalJobThatAnotherRequestCreatedIsAnsweredWith200() {
        // The duplicate was created by a concurrent request after this one could have looked: only the queue knows
        Job existing = FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.QUEUED);
        fake.submit = request -> new Enqueued(existing, false);

        ResponseEntity<JobJson> response = controller.create(new NewJobs.NewJob(JobType.ANALYSE, 7, null, Map.of()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().id()).isEqualTo(ID.value());
    }

    @Test
    void aNewJobIsAnsweredWith202EvenWhenTheListAlreadyHasIt() {
        Job created = fake.put(FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.QUEUED));
        fake.submit = request -> new Enqueued(created, true);

        ResponseEntity<JobJson> response = controller.create(new NewJobs.NewJob(JobType.ANALYSE, 7, null, Map.of()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void aTypeWithoutAHandlerIsRefusedWithATypedCode() {
        assertThatThrownBy(() -> controller.create(new NewJobs.NewJob(JobType.REVIEW, 7, null, Map.of())))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "NO_HANDLER");
                    assertThat(e.getBody().getDetail()).isEqualTo("No handler for REVIEW jobs yet");
                });
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.BUDGET_EXCEEDED));
        assertThatThrownBy(() -> controller.resume(ID.value()))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "NO_HANDLER");
                });
    }

    @Test
    void theDetailCarriesTheLatestEventsReadWithALimit() {
        fake.put(FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.RUNNING));
        for (int i = 1; i <= JobsController.RECENT_EVENTS + 10; i++) {
            fake.store(ID, "e" + i);
        }
        FakeJobs.Events limitedOnly = fake.events;
        JobsController reading = new JobsController(
                fake.queue,
                new FailingAfter(limitedOnly),
                JobHandlers.of(List.of()),
                new InMemoryPrSnapshots(),
                new dev.joao.skeptic.app.api.prs.PrHeads(new InMemoryPrSnapshots()),
                new dev.joao.skeptic.core.testing.InMemoryCodeFacts());

        JobsController.JobDetail detail = reading.get(ID.value());

        assertThat(detail.recentEvents()).hasSize(JobsController.RECENT_EVENTS);
        assertThat(detail.recentEvents().getFirst().sequence()).isEqualTo(11);
        assertThat(detail.recentEvents().getLast().sequence()).isEqualTo(JobsController.RECENT_EVENTS + 10);
    }

    /**
     * F13-2: a running review's outcome says how its own export ended, even once the export's event is out of the
     * latest events, and says why it was skipped.
     */
    @Test
    void aReviewsOutcomeCarriesItsExportBeforeItEnds() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.RUNNING));
        fake.events.emit(
                ID,
                "export-outcome",
                "succeeded: EXPORTED: 1 edit(s) written. 1 edit(s) lapsed: 7-W2 is no longer in the Findings",
                java.util.OptionalLong.empty());
        for (int i = 1; i <= JobsController.RECENT_EVENTS + 10; i++) {
            fake.events.emit(ID, "tool", "call " + i, java.util.OptionalLong.empty());
        }

        assertThat(controller.get(ID.value()).outcome())
                .hasValueSatisfying(outcome -> assertThat(outcome)
                        .startsWith("export before the review: ")
                        .contains("1 edit(s) lapsed: 7-W2"));

        fake.events.emit(
                ID,
                "review-outcome",
                "succeeded | export before the review: succeeded: EXPORTED: 1 edit(s) lapsed",
                java.util.OptionalLong.empty());
        assertThat(controller.get(ID.value()).outcome())
                .hasValue("succeeded | export before the review: succeeded: EXPORTED: 1 edit(s) lapsed");
    }

    /**
     * Wave UXa review, UX4-7: each tool call stores about three events, so a review with hundreds of calls pushed its
     * export past any fixed look-back. The export is read by its type, however far back it is.
     */
    @Test
    void aReviewsExportIsFoundBehindThousandsOfToolCallEvents() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.RUNNING));
        fake.events.emit(
                ID, "export-outcome", "succeeded: EXPORTED: 3 edit(s) written", java.util.OptionalLong.empty());
        for (int i = 1; i <= 2_100; i++) {
            fake.events.emit(ID, "tool-use", "call " + i, java.util.OptionalLong.empty());
        }

        assertThat(controller.get(ID.value()).outcome())
                .hasValue("export before the review: succeeded: EXPORTED: 3 edit(s) written");
    }

    /**
     * F17-4: a resumed review runs no export of its own, so its last {@code review-outcome} has no export part. The
     * outcome still names the export the first attempt ran.
     */
    @Test
    void aResumedReviewsOutcomeStillNamesItsExport() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.SUCCEEDED));
        fake.events.emit(
                ID,
                "export-outcome",
                "succeeded: EXPORTED: 1 edit(s) lapsed: 7-W2 is no longer in the Findings",
                java.util.OptionalLong.empty());
        fake.events.emit(
                ID,
                "review-outcome",
                "budget exceeded | export before the review: succeeded: EXPORTED: 1 edit(s) lapsed: 7-W2 is no"
                        + " longer in the Findings",
                java.util.OptionalLong.empty());
        fake.events.emit(ID, "resumed", "resumed by the user", java.util.OptionalLong.empty());
        for (int i = 1; i <= JobsController.RECENT_EVENTS + 10; i++) {
            fake.events.emit(ID, "tool", "call " + i, java.util.OptionalLong.empty());
        }
        fake.events.emit(ID, "review-outcome", "succeeded", java.util.OptionalLong.empty());

        assertThat(controller.get(ID.value()).outcome())
                .hasValue("succeeded | export before the review: succeeded: EXPORTED: 1 edit(s) lapsed: 7-W2 is no"
                        + " longer in the Findings");
    }

    @Test
    void aReviewWhoseExportWasSkippedSaysWhy() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.RUNNING));
        fake.events.emit(
                ID,
                "export-skipped",
                "2 pending edit(s) stay pending: the linter does not accept the human pass",
                java.util.OptionalLong.empty());

        assertThat(controller.get(ID.value()).outcome())
                .hasValue("export before the review: skipped: 2 pending edit(s) stay pending: the linter does not"
                        + " accept the human pass");
    }

    /** F13-5: the dismiss is the queue's answer, 202 with the job or 409. */
    @Test
    void aDismissIsWhatTheQueueSays() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.BUDGET_EXCEEDED));
        fake.dismiss = (id, reason) -> false;
        assertThatThrownBy(() -> controller.dismiss(ID.value()))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getBody().getDetail()).contains("BUDGET_EXCEEDED", "can't be dismissed");
                });

        List<String> reasons = new java.util.ArrayList<>();
        fake.dismiss = (id, reason) -> {
            reasons.add(reason);
            fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.CANCELLED));
            return true;
        };
        ResponseEntity<JobJson> response = controller.dismiss(ID.value());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(reasons).containsExactly(JobsController.DISMISSED_BY_USER);
    }

    @Test
    void theListIsTheQueuesLatestJobsUpToTheLimit() {
        for (int i = 1; i <= 5; i++) {
            fake.put(FakeJobs.job("01J0000000000000000000000" + i, JobType.ANALYSE, 7, JobStatus.QUEUED));
        }

        assertThat(controller.list(7, null, 2))
                .extracting(JobJson::id)
                .containsExactly("01J00000000000000000000005", "01J00000000000000000000004");
    }

    private void step(String type, java.util.Map<String, Object> detail) {
        fake.events.emit(ID, type, type, java.util.Optional.of(detail), java.util.OptionalLong.empty());
    }

    /**
     * Wave UXb review, U7-2: a finished run's header counted only the latest 50 events of the detail, so a review of
     * 240 tool calls read "Tool calls 16". The detail counts the whole run, by the live trace's rules.
     */
    @Test
    void aFinishedReviewsDetailCountsTheWholeRun() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.SUCCEEDED));
        fake.events.emit(ID, "stage-started", "review", java.util.OptionalLong.empty());
        for (int i = 1; i <= 120; i++) {
            java.util.Map<String, Object> use = new java.util.LinkedHashMap<>();
            use.put("turn", (long) i);
            use.put("kind", "TOOL");
            use.put("toolUseId", "tu_" + i);
            use.put("tool", "Read");
            use.put("target", "src/F" + (i % 100) + ".java");
            step("tool-use", use);
            java.util.Map<String, Object> result = new java.util.LinkedHashMap<>(use);
            result.put("outcome", "OK");
            step("tool-result", result);
        }
        for (String tool :
                List.of("submit_finding", "submit_finding", "submit_finding", "submit_hint", "submit_disposition")) {
            step(
                    "submission",
                    java.util.Map.of(
                            "turn",
                            121L,
                            "kind",
                            "SUBMISSION",
                            "toolUseId",
                            "s_" + tool + fake.stored.size(),
                            "tool",
                            "mcp__skeptic__" + tool));
        }
        step(
                "usage",
                java.util.Map.of(
                        "turn",
                        121L,
                        "kind",
                        "USAGE",
                        "tokensIn",
                        900_000L,
                        "tokensOut",
                        40_000L,
                        "costUsd",
                        2.1,
                        "estimated",
                        true));
        step("result", java.util.Map.of("turn", 122L, "kind", "RESULT", "costUsd", 2.5));
        step("usage", java.util.Map.of("turn", 122L, "kind", "USAGE", "costUsd", 9.0, "estimated", true));

        JobsController.JobDetail detail = controller.get(ID.value());

        assertThat(detail.recentEvents()).hasSize(JobsController.RECENT_EVENTS);
        RunCounts counts = detail.runCounts().orElseThrow();
        assertThat(counts.toolCalls()).isEqualTo(125);
        assertThat(counts.filesRead()).isEqualTo(100);
        assertThat(counts.submissions()).isEqualTo(new RunCounts.Submissions(3, 1, 1));
        assertThat(counts.turns()).isEqualTo(122);
        assertThat(counts.tokensIn()).hasValue(900_000L);
        assertThat(counts.tokensOut()).hasValue(40_000L);
        assertThat(counts.costUsd())
                .as("the result's cost, not a later estimate")
                .hasValue(2.5);
        assertThat(counts.estimated()).isFalse();
        assertThat(counts.finished()).isTrue();
        assertThat(counts.complete()).isTrue();
        assertThat(counts.throughSequence()).isEqualTo(fake.stored.size());
        OpenApiContract.get()
                .assertValid(
                        "GET",
                        "/api/jobs/{id}",
                        200,
                        "application/json",
                        tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(detail));
    }

    /** A job that is not the agent's has no run counts, and only a review has denials. */
    @Test
    void anotherJobHasNoRunCountsOrDenials() {
        fake.put(FakeJobs.job(ID.value(), JobType.EXPORT, 7, JobStatus.SUCCEEDED));

        JobsController.JobDetail detail = controller.get(ID.value());

        assertThat(detail.runCounts()).isEmpty();
        assertThat(detail.permissionDenials()).isEmpty();
    }

    /**
     * Wave UXb review, U7-5: the detail sent no {@code permissionDenials}, so the job page always said 0. A review's
     * denials are sent, each input cleaned, cut and its credentials and home directory hidden.
     */
    @Test
    void aReviewsDetailSendsItsPermissionDenials() {
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.SUCCEEDED));
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
                new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean(
                "runs",
                new DenyingRuns(List.of(
                        new dev.joao.skeptic.workflows.review.ReviewRuns.Denial(
                                1,
                                "Bash",
                                "tu_1",
                                "{\"command\":\"curl -H 'Authorization: Bearer tok-1' https://x.example ‮ /Users/me/x"
                                        + "y".repeat(5_000) + "\"}",
                                dev.joao.skeptic.ai.runner.RunOutcome.Denial.Category.NETWORK,
                                true),
                        new dev.joao.skeptic.workflows.review.ReviewRuns.Denial(
                                2,
                                "Edit",
                                "tu_2",
                                "{\"file_path\":\"a.java\"}",
                                dev.joao.skeptic.ai.runner.RunOutcome.Denial.Category.WRITE,
                                false))));
        JobsController reading = new JobsController(
                fake.queue,
                fake.events,
                JobHandlers.of(List.of()),
                new InMemoryPrSnapshots(),
                new dev.joao.skeptic.app.api.prs.PrHeads(new InMemoryPrSnapshots()),
                new dev.joao.skeptic.core.testing.InMemoryCodeFacts(),
                beans.getBeanProvider(dev.joao.skeptic.workflows.review.ReviewRuns.class),
                java.util.Optional.of("/Users/me"));

        List<JobsController.DenialJson> denials =
                reading.get(ID.value()).permissionDenials().orElseThrow();

        assertThat(denials).hasSize(2);
        assertThat(denials.get(0).tool()).isEqualTo("Bash");
        assertThat(denials.get(0).flagged()).isTrue();
        assertThat(denials.get(0).input())
                .contains("Authorization: [redacted]", "~/x")
                .doesNotContain("tok-1", "/Users/me", "‮");
        assertThat(denials.get(0).input().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(JobsController.DenialJson.INPUT_BYTES);
        assertThat(denials.get(1))
                .isEqualTo(new JobsController.DenialJson("Edit", "{\"file_path\":\"a.java\"}", false));
    }

    /** Review runs that record only denials. */
    private record DenyingRuns(List<dev.joao.skeptic.workflows.review.ReviewRuns.Denial> denied)
            implements dev.joao.skeptic.workflows.review.ReviewRuns {
        @Override
        public java.util.Optional<ReviewRun> find(JobId job) {
            return java.util.Optional.empty();
        }

        @Override
        public List<Call> calls(JobId job) {
            return List.of();
        }

        @Override
        public List<Denial> denials(JobId job) {
            return denied;
        }

        @Override
        public List<CanaryHit> canaryHits(JobId job) {
            return List.of();
        }

        @Override
        public List<dev.joao.skeptic.core.finding.FindingSubmission> submissions(JobId job) {
            return List.of();
        }
    }

    /** An event stream whose whole-history read fails, so only the limited read can serve the detail. */
    private record FailingAfter(FakeJobs.Events delegate) implements dev.joao.skeptic.jobs.JobEventStream {
        @Override
        public dev.joao.skeptic.core.job.JobEvent emit(
                JobId job, String type, String summary, java.util.OptionalLong traceOffset) {
            return delegate.emit(job, type, summary, traceOffset);
        }

        @Override
        public List<dev.joao.skeptic.core.job.JobEvent> after(JobId job, long afterSequence) {
            throw new AssertionError("the detail must not read every event");
        }

        @Override
        public List<dev.joao.skeptic.core.job.JobEvent> latest(JobId job, int limit) {
            return delegate.latest(job, limit);
        }

        @Override
        public Subscription subscribe(java.util.function.Consumer<dev.joao.skeptic.core.job.JobEvent> listener) {
            return delegate.subscribe(listener);
        }
    }

    private static final class NoOp implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) {}

        @Override
        public boolean isDeterministic() {
            return true;
        }
    }
}
