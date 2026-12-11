package dev.joao.skeptic.workflows.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.explain.ExplanationRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The {@code explanation} table (AI-9, V021): a request is claimed once, a refused one withdrawn, endings and
 * explanations stored and read back, older ones kept, and an explanation out of date on a new head or a new overlay
 * commit of a module its stories touch.
 */
class ExplanationsTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final CommitSha NEXT = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");
    private static final Instant AT = Instant.parse("2026-12-11T11:00:00Z");
    private static final JobId PLAN = JobId.of("01JF5Q7A00000000000000PA01");
    private static final JobId JOB = JobId.of("01JF5Q7A00000000000000J0B1");
    private static final JobId OTHER = JobId.of("01JF5Q7A00000000000000J0B2");

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    private final ExplanationRepository repository = new ExplanationRepository(db.dataSource());

    @AfterEach
    void tearDown() {
        db.close();
    }

    private Explanations.Stored request(String id, Instant at) {
        return repository.request(new Explanations.Request(id, PR, HEAD, BASE, PLAN, "claude-opus-5-5", "medium", at));
    }

    @Test
    void aRequestIsClaimedOnceAndOnlyByItsJob() {
        request("01JF5Q7A0000000000000REQ01", Instant.parse("2026-12-11T10:00:00Z"));
        repository.queued("01JF5Q7A0000000000000REQ01", JOB);

        assertThat(repository.claim("01JF5Q7A0000000000000REQ01", OTHER, AT)).isFalse();
        assertThat(repository.claim("01JF5Q7A0000000000000REQ01", JOB, AT)).isTrue();
        assertThat(repository.claim("01JF5Q7A0000000000000REQ01", JOB, AT)).isFalse();
        assertThat(repository.find("01JF5Q7A0000000000000REQ01").orElseThrow().status())
                .isEqualTo("RUNNING");
    }

    @Test
    void aRequestIsBoundToOneJobOnlyAndAnUnboundOneIsNeverClaimed() {
        request("01JF5Q7A0000000000000REQ01", Instant.parse("2026-12-11T10:00:00Z"));

        assertThat(repository.claim("01JF5Q7A0000000000000REQ01", JOB, AT)).isFalse();
        repository.queued("01JF5Q7A0000000000000REQ01", JOB);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> repository.queued("01JF5Q7A0000000000000REQ01", OTHER))
                .isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> repository.queued("01JF5Q7A0000000000000REQ09", OTHER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(repository.find("01JF5Q7A0000000000000REQ01").orElseThrow().job())
                .contains(JOB);
    }

    @Test
    void onlyARequestNoJobClaimedIsWithdrawn() {
        request("01JF5Q7A0000000000000REQ01", Instant.parse("2026-12-11T10:00:00Z"));
        request("01JF5Q7A0000000000000REQ02", Instant.parse("2026-12-11T10:01:00Z"));
        repository.queued("01JF5Q7A0000000000000REQ02", JOB);
        repository.claim("01JF5Q7A0000000000000REQ02", JOB, AT);

        assertThat(repository.withdraw("01JF5Q7A0000000000000REQ01")).isTrue();
        assertThat(repository.withdraw("01JF5Q7A0000000000000REQ02")).isFalse();
        assertThat(repository.find("01JF5Q7A0000000000000REQ01")).isEmpty();
        assertThat(repository.find("01JF5Q7A0000000000000REQ02")).isPresent();
    }

    @Test
    void anEndingIsStoredOnceWithItsExplanationAndOlderOnesAreKept() {
        request("01JF5Q7A0000000000000REQ01", Instant.parse("2026-12-11T10:00:00Z"));
        request("01JF5Q7A0000000000000REQ02", Instant.parse("2026-12-11T10:05:00Z"));
        repository.queued("01JF5Q7A0000000000000REQ02", JOB);
        repository.claim("01JF5Q7A0000000000000REQ02", JOB, Instant.parse("2026-12-11T10:05:01Z"));
        repository.started(
                JOB,
                List.of(
                        new Explanations.ModuleCommit("core", Optional.of("abc")),
                        new Explanations.ModuleCommit("web", Optional.empty())),
                new BigDecimal("4.5"),
                Path.of("/runs/x"));
        repository.recordCall(JOB, 0.42, 100, 20, 3);
        Explanation explanation = new Explanation(
                List.of(new Explanation.Story(
                        "S1", "The flow.", List.of(new Explanation.StageNote("a.B#c()", "A note.")))),
                2,
                List.of("one", "two"));
        repository.finish(
                JOB, JobStatus.SUCCEEDED, Optional.empty(), Optional.of("done"), Optional.of(explanation), AT);
        repository.finish(JOB, JobStatus.FAILED, Optional.of("LATE"), Optional.empty(), Optional.empty(), AT);

        Explanations.Stored latest = repository.latest(PR).orElseThrow();
        assertThat(latest.id()).isEqualTo("01JF5Q7A0000000000000REQ02");
        assertThat(latest.status()).isEqualTo("SUCCEEDED");
        assertThat(latest.stories()).isEqualTo(explanation.stories());
        assertThat(latest.dropped()).isEqualTo(2);
        assertThat(latest.droppedReasons()).containsExactly("one", "two");
        assertThat(latest.costUsd()).isEqualTo(0.42);
        assertThat(latest.budgetUsd()).contains(new BigDecimal("4.5"));
        assertThat(latest.overlay())
                .containsExactly(
                        new Explanations.ModuleCommit("core", Optional.of("abc")),
                        new Explanations.ModuleCommit("web", Optional.empty()));
        assertThat(repository.of(PR)).hasSize(2);
        assertThat(repository.ofJob(JOB)).contains(latest);
    }

    private static ExplainOverlay commits(Map<String, String> commits) {
        return new ExplainOverlay() {
            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return Optional.empty();
            }

            @Override
            public Optional<String> commitOf(String module, CommitSha viewed) {
                return Optional.ofNullable(commits.get(module));
            }

            @Override
            public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return List.of();
            }
        };
    }

    @Test
    void anExplanationIsOutOfDateOnANewHeadOrANewOverlayCommit() {
        request("01JF5Q7A0000000000000REQ01", Instant.parse("2026-12-11T10:00:00Z"));
        repository.queued("01JF5Q7A0000000000000REQ01", JOB);
        repository.claim("01JF5Q7A0000000000000REQ01", JOB, AT);
        repository.started(
                JOB, List.of(new Explanations.ModuleCommit("core", Optional.of("abc"))), BigDecimal.ONE, Path.of("/r"));
        Explanations.Stored stored = repository.ofJob(JOB).orElseThrow();
        Map<String, String> now = new HashMap<>(Map.of("core", "abc"));

        assertThat(OutOfDate.of(stored, Optional.of(HEAD), commits(now))).isEmpty();
        assertThat(OutOfDate.of(stored, Optional.empty(), commits(now))).isEmpty();
        assertThat(OutOfDate.of(stored, Optional.of(NEXT), commits(now))).containsExactly(OutOfDate.HEAD_CHANGED);

        now.put("core", "def");
        assertThat(OutOfDate.of(stored, Optional.of(HEAD), commits(now))).containsExactly(OutOfDate.OVERLAY_CHANGED);
        assertThat(OutOfDate.of(stored, Optional.of(NEXT), commits(now)))
                .containsExactly(OutOfDate.HEAD_CHANGED, OutOfDate.OVERLAY_CHANGED);

        now.remove("core");
        assertThat(OutOfDate.of(stored, Optional.of(HEAD), commits(now))).containsExactly(OutOfDate.OVERLAY_CHANGED);
    }

    @Test
    void paramsAreARequestIdAndNothingElse() {
        assertThat(ExplainParams.parse("{\"request\":\"01JF5Q7A0000000000000REQ01\"}"))
                .isEqualTo(new ExplainParams.Parsed.Valid(new ExplainParams("01JF5Q7A0000000000000REQ01")));
        assertThat(ExplainParams.parse("{\"request\":\"01JF5Q7A0000000000000REQ01\",\"pr\":1}"))
                .isInstanceOf(ExplainParams.Parsed.Invalid.class);
        assertThat(ExplainParams.parse("{\"request\":\"x\"}")).isInstanceOf(ExplainParams.Parsed.Invalid.class);
        assertThat(ExplainParams.parse("{}")).isInstanceOf(ExplainParams.Parsed.Invalid.class);
        assertThat(ExplainParams.parse("[]")).isInstanceOf(ExplainParams.Parsed.Invalid.class);
        assertThat(ExplainParams.parse("not json")).isInstanceOf(ExplainParams.Parsed.Invalid.class);
        assertThat(new ExplainParams("01JF5Q7A0000000000000REQ01").toJson())
                .isEqualTo("{\"request\":\"01JF5Q7A0000000000000REQ01\"}");
    }
}
