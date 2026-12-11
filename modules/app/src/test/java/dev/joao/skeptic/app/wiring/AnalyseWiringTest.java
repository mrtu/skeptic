package dev.joao.skeptic.app.wiring;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.wiring.IndexWiring.IndexDatabase;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.workflows.analyse.AnalyseHandler;
import dev.joao.skeptic.workflows.analyse.ReviewContexts;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The real wiring of the analyse job (WF-5): the handler registered for {@link JobType#ANALYSE}, the stored plans as
 * the app's {@link PlanSource} behind the {@code plan} and {@code unit} MCP tools, the user's review context, and the
 * index scheduler's hook enqueuing the analyse once both sides of a synced head are indexed.
 */
@SpringBootTest
@ActiveProfiles("test")
class AnalyseWiringTest {
    private static final Path DATA = tempDir();
    private static final PrNumber PR = PrNumber.of(7101);
    private static final CommitSha HEAD = CommitSha.of("d".repeat(40));
    private static final CommitSha MERGE_BASE = CommitSha.of("e".repeat(40));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("skeptic.data-dir", DATA::toString);
        registry.add("skeptic.run-root", () -> DATA.resolve("runs").toString());
    }

    @Autowired
    JobHandlers handlers;

    @Autowired
    PlanSource planSource;

    @Autowired
    StoredPlans storedPlans;

    @Autowired
    ReviewContexts contexts;

    @Autowired
    McpWiring.Ports mcpPorts;

    @Autowired
    IndexScheduler scheduler;

    @Autowired
    IndexDatabase database;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    JobQueue queue;

    @Autowired
    DataSource dataSource;

    @Test
    void theAnalyseHandlerIsRegisteredWithItsStages() {
        assertThat(handlers.handler(JobType.ANALYSE)).containsInstanceOf(AnalyseHandler.class);
        assertThat(handlers.stages(JobType.ANALYSE)).containsExactly("changes", "impact", "signals", "plan", "facts");
    }

    @Test
    void theStoredPlansAreThePlanSourceTheMcpToolsRead() {
        assertThat(planSource).isSameAs(storedPlans);
        PlanTools.Sources sources = mcpPorts.plans().orElseThrow();
        assertThat(sources.plans()).isSameAs(storedPlans);
        assertThat(sources.indexes()).isSameAs(storedPlans);
        assertThat(sources.contexts()).isSameAs(contexts);
        // No OverlayQuery bean until APP-7
        assertThat(sources.overlay()).isEmpty();
        assertThat(McpWiring.tools(mcpPorts, new dev.joao.skeptic.app.mcp.McpJson())
                        .orElseThrow()
                        .listTools())
                .contains("plan", "unit")
                .doesNotContain("overlay");
    }

    @Test
    void theIndexThatMakesASyncedHeadReadyEnqueuesItsAnalyse() {
        snapshots.save(new PrSnapshot(
                PR,
                "t",
                "a",
                "https://example/pull/7101",
                "master",
                HEAD,
                MERGE_BASE,
                MERGE_BASE,
                Instant.parse("2026-12-11T10:00:00Z"),
                new PrContext(
                        PR, "t", "a", "", "OPEN", "master", MERGE_BASE, List.of(), List.of(), List.of(), List.of())));
        IndexStore store = new IndexStore(database.dataSource());
        for (CommitSha commit : List.of(HEAD, MERGE_BASE)) {
            store.ready(
                    store.begin(commit, Instant.parse("2026-12-11T10:00:00Z")),
                    new IndexStore.Completion(
                            1, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty()),
                    Instant.parse("2026-12-11T10:01:00Z"));
        }
        JobId index = JobId.of("01JDXANA00000000000000WR01");
        JdbcClient.create(dataSource)
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'INDEX', NULL, ?, '{}', ?, 'SUCCEEDED', 1, '2026-12-11T10:01:00Z')
                        """)
                .params(index.value(), HEAD.hex(), index.value())
                .update();

        scheduler.afterIndex(index);

        await("the analyse to be enqueued", () -> !analyseJobs().isEmpty());
        assertThat(analyseJobs())
                .singleElement()
                .satisfies(j -> assertThat(j.headSha()).contains(HEAD.hex()));
    }

    private List<Job> analyseJobs() {
        return queue.list(JobFilter.forPr(PR.value())).stream()
                .filter(j -> j.type() == JobType.ANALYSE)
                .toList();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-analyse-wiring")
                    .toAbsolutePath()
                    .toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
