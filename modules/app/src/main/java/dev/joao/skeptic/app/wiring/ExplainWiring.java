package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.ai.rundir.ExplainDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.app.api.explain.ExplainGate;
import dev.joao.skeptic.app.api.explain.ExplainProperties;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.ExplainRegistries;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.wiring.ReviewWiring.ClaudeSetup;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.ExplainTools;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.explain.ExplainHandler;
import dev.joao.skeptic.workflows.explain.ExplainHints;
import dev.joao.skeptic.workflows.explain.ExplainOverlay;
import dev.joao.skeptic.workflows.explain.ExplainSettings;
import dev.joao.skeptic.workflows.explain.Explanations;
import dev.joao.skeptic.workflows.review.ReviewSources;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The agent's explanation of a PR's impacted flows, the {@code EXPLAIN} job (AI-9, explain-mode §7.1): the explanation
 * store, the sink {@code submit_explanation} writes to, the overlay it reads, the handler on the ask lane, the gate the
 * API asks before storing a request, and the per-job MCP registries an explain token is served.
 *
 * <p>Settings come from {@code skeptic.explain.*} ({@link ExplainProperties}), checked when the app starts, with the
 * review's run root, MCP endpoint and allowed models. Like the ask, the handler is registered only when {@code claude}
 * and the settings schema can be found: without them the API refuses {@code EXPLAIN} with {@code NO_HANDLER}.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class ExplainWiring {

    private static final String MCP_TOOLS = "mcp/mcp-tools.json";

    @Bean
    Explanations explanations(DataSource dataSource, MigratedSchema migrated) {
        return Explanations.sqlite(dataSource);
    }

    /** Where {@code submit_explanation} keeps a job's explanation until its handler seals it. */
    @Bean
    ExplainSink explainSink() {
        return ExplainSink.inMemory();
    }

    /** The overlay through OVL-3's reader when the app has one, else none: no notes, no module commits. */
    @Bean
    ExplainOverlay explainOverlay(Optional<OverlayQuery> overlay) {
        return overlay.map(ExplainOverlay::of).orElseGet(ExplainOverlay::none);
    }

    /** The pre-flight gate the explanation's runner asks, so the API refuses before storing what the job would. */
    @Bean
    ExplainGate explainGate(ClaudeSetup setup) {
        return () ->
                setup.claude().isPresent() ? setup.claude().get().gate().refusal() : Optional.of(setup.unavailable());
    }

    /**
     * The tools of each explain job, the read tools over the review's ports and the code intelligence, and
     * {@code submit_graph_note} over the graph-note store (at most 200 a run, FIX-38), built once per job and bound to
     * its scope. Without a port they need, an explain token's requests get 503: the explanation's start-up check
     * expects the graph-note tool, so a registry without it is never served.
     */
    @Bean
    ExplainRegistries explainRegistries(
            Optional<PrSnapshots> snapshots,
            Optional<FactsStore> facts,
            Optional<GitObjects> git,
            Optional<DiffSource> diffs,
            Optional<CodeIntel> intel,
            Optional<CodeFacts> code,
            Optional<GraphNoteSink> graphNotes,
            ExplainSink sink,
            McpJson json) {
        if (snapshots.isEmpty()
                || facts.isEmpty()
                || git.isEmpty()
                || diffs.isEmpty()
                || intel.isEmpty()
                || code.isEmpty()
                || graphNotes.isEmpty()) {
            log.warn("MCP explain tools unavailable, an explain token's requests answer 503: a port has no bean");
            return ExplainRegistries.unavailable();
        }
        AskTools.Sources sources = new AskTools.Sources(
                snapshots.get(), facts.get(), git.get(), diffs.get(), intel.get(), code.get(), Optional.empty());
        return ExplainRegistries.of(scope -> ExplainTools.createRegistry(
                scope, sink, sources, graphNotes, json.mapper(), ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES));
    }

    /** The settings of the {@code EXPLAIN} job: {@code skeptic.explain.*} beside the review's. */
    static ExplainSettings settings(SkepticProperties skeptic, ExplainProperties explain, int port) throws IOException {
        SkepticProperties.Review review = skeptic.review();
        List<String> tools;
        try (InputStream contract = contract()) {
            tools = RunDirectories.explainMcpTools(contract);
        }
        return new ExplainSettings(
                skeptic.runRoot().toAbsolutePath().normalize(),
                review.mcpUrl() != null && !review.mcpUrl().isBlank()
                        ? review.mcpUrl()
                        : "http://127.0.0.1:" + port + "/mcp",
                explain.model(review),
                explain.effortOrDefault(),
                Set.copyOf(review.models()),
                explain.budgetOrDefault(),
                explain.maxDurationOrDefault(),
                tools);
    }

    /**
     * Checks {@code skeptic.explain.*} against the review's models when the app starts, whether or not {@code claude}
     * can be found, so a bad property never waits for the first explanation.
     */
    @Bean
    ExplainSettings explainSettings(
            SkepticProperties skeptic,
            ExplainProperties explain,
            @org.springframework.beans.factory.annotation.Value("${server.port:7779}") int port) {
        try {
            return settings(skeptic, explain, port);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the explanation's tools from the MCP contract", e);
        }
    }

    /** No bean ({@code null}) when {@code claude} or the settings schema can't be found: EXPLAIN jobs are refused. */
    @Bean
    JobHandlers.@Nullable Registration explainRegistration(
            SkepticProperties skeptic,
            ExplainSettings settings,
            ClaudeSetup setup,
            ObjectProvider<JobQueue> queue,
            PrSnapshots snapshots,
            StoredPlans plans,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines,
            CodeFacts codeFacts,
            FindingQuery findingQuery,
            ExplainOverlay overlay,
            ExplainSink sink,
            TokenIssuer tokens,
            JobEventStream events,
            Downtime downtime,
            DataSource dataSource,
            Clock clock,
            MigratedSchema migrated) {
        if (setup.claude().isEmpty()) {
            log.warn("{}: EXPLAIN jobs are refused", setup.unavailable());
            return null;
        }
        ReviewWiring.Claude claude = setup.claude().get();
        ExplainDirectoryBuilder directories;
        try {
            directories = directories(skeptic);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the explanation's run directory inputs", e);
        }
        ExplainHandler handler = new ExplainHandler(
                settings,
                new ExplainHandler.Ports(
                        ReviewSources.jobs(queue::getObject),
                        snapshots,
                        plans,
                        diffs,
                        codeFacts,
                        findingQuery,
                        AnchorService.create(git, diffs, lines),
                        ExplainHints.sqlite(dataSource),
                        overlay,
                        sink,
                        directories,
                        claude.runner(),
                        claude.gate(),
                        tokens,
                        events,
                        downtime,
                        dataSource,
                        clock));
        log.info(
                "EXPLAIN jobs registered: model {}, effort {}, at most {} USD an explanation",
                settings.model(),
                settings.effort(),
                settings.budgetUsd());
        return new JobHandlers.Registration(JobType.EXPLAIN, handler);
    }

    /** The explanation's run directory builder, with the settings schema the review uses. */
    private static ExplainDirectoryBuilder directories(SkepticProperties skeptic) throws IOException {
        SkepticProperties.Review review = skeptic.review();
        Path configured = review.settingsSchema() != null
                ? review.settingsSchema().toAbsolutePath().normalize()
                : null;
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath();
        Path writingStyle =
                review.userClaudeMd() != null ? review.userClaudeMd() : home.resolve(".claude-optz/CLAUDE.md");
        try (InputStream schema =
                        configured != null ? Files.newInputStream(configured) : RunDirectories.settingsSchema();
                InputStream tools = contract()) {
            return RunDirectories.explainBuilder(schema, tools, ReviewWiring.writingStyle(writingStyle));
        }
    }

    private static InputStream contract() throws IOException {
        InputStream in = ExplainWiring.class.getClassLoader().getResourceAsStream(MCP_TOOLS);
        if (in == null) {
            throw new IOException(MCP_TOOLS + " is not on the classpath");
        }
        return in;
    }
}
