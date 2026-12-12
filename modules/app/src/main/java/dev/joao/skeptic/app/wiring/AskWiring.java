package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.ai.rundir.AskDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.app.api.findings.AskGate;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.AskRegistries;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.wiring.ReviewWiring.ClaudeSetup;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.nav.CompileErrorSource;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.workflows.ask.AskHandler;
import dev.joao.skeptic.workflows.ask.AskRuns;
import dev.joao.skeptic.workflows.ask.AskSettings;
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
 * An agent's reply on a finding thread, the {@code ASK} job (THR-4, THR-5, finding-threads §2): the findings ports it
 * reads and writes (threads, the ask sink, the history, rollbacks), the handler on the jobs' ask lane, the pre-flight
 * gate the API asks before posting, and the per-job MCP registries an ask token is served.
 *
 * <p>Settings come from {@code skeptic.ask.*} ({@link SkepticProperties.Ask}), checked when the app starts, with the
 * review's run root, reviews directory, MCP endpoint and allowed models. Like the review, the handler is registered
 * only when {@code claude} and the settings schema can be found: without them the API refuses {@code ASK} with {@code
 * NO_HANDLER}. A reply writes no review file, so {@code EditsController.WRITERS} does not name it.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class AskWiring {

    private static final String MCP_TOOLS = "mcp/mcp-tools.json";

    @Bean
    Threads threads(DataSource dataSource, UlidGenerator ids, Clock clock, MigratedSchema migrated) {
        return FindingsModule.threads(dataSource, ids, clock);
    }

    /** Where the ask tools store a reply and proposals, the proposals judged by the app's one {@link PendingEdits}. */
    @Bean
    AskSink askSink(
            DataSource dataSource, PendingEdits edits, UlidGenerator ids, Clock clock, MigratedSchema migrated) {
        return FindingsModule.askSink(dataSource, edits, ids, clock);
    }

    /** The findings' history, on the writer data source: a read folds unattributed changes first. */
    @Bean
    FindingEvents findingEvents(DataSource dataSource, UlidGenerator ids, MigratedSchema migrated) {
        return FindingsModule.events(dataSource, ids);
    }

    /** "Revert to here", with the shared reopen probe the pending edits and the exporter ask. */
    @Bean
    Rollbacks rollbacks(
            DataSource dataSource,
            GitObjects git,
            UlidGenerator ids,
            Clock clock,
            ReopenProbe reopen,
            MigratedSchema migrated) {
        return FindingsModule.rollbacks(dataSource, git, ids, clock, reopen);
    }

    @Bean
    AskRuns askRuns(DataSource dataSource, MigratedSchema migrated) {
        return AskRuns.sqlite(dataSource);
    }

    /** The pre-flight gate a reply's runner asks, so the API refuses before posting what the job would refuse. */
    @Bean
    AskGate askGate(ClaudeSetup setup) {
        return () ->
                setup.claude().isPresent() ? setup.claude().get().gate().refusal() : Optional.of(setup.unavailable());
    }

    /**
     * The tools of each ask job, built over the review's read ports and the code intelligence once per job, bound to
     * the job's scope, with {@code submit_graph_note} over the graph-note store (at most 10 a reply, FIX-38). Each job
     * gets its own registry. Without a port they need, an ask token's requests get 503, as a review's do: the ask's
     * start-up check expects the graph-note tool, so a registry without it is never served.
     */
    @Bean
    AskRegistries askRegistries(
            Optional<PrSnapshots> snapshots,
            Optional<FactsStore> facts,
            Optional<GitObjects> git,
            Optional<DiffSource> diffs,
            Optional<CodeIntel> intel,
            Optional<CodeFacts> code,
            Optional<CompileErrorSource> compileErrors,
            Optional<GraphNoteSink> graphNotes,
            AskSink sink,
            McpJson json) {
        if (snapshots.isEmpty()
                || facts.isEmpty()
                || git.isEmpty()
                || diffs.isEmpty()
                || intel.isEmpty()
                || code.isEmpty()
                || graphNotes.isEmpty()) {
            log.warn("MCP ask tools unavailable, an ask token's requests answer 503: a port has no bean");
            return AskRegistries.unavailable();
        }
        AskTools.Sources sources = new AskTools.Sources(
                snapshots.get(), facts.get(), git.get(), diffs.get(), intel.get(), code.get(), compileErrors.map(c ->
                        (dev.joao.skeptic.core.code.CompileErrorSource) c));
        return AskRegistries.of(scope -> AskTools.createRegistry(
                scope, sink, sources, graphNotes, json.mapper(), ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES));
    }

    /** The settings of the {@code ASK} job: {@code skeptic.ask.*} beside the review's. */
    static AskSettings settings(SkepticProperties skeptic, int port) throws IOException {
        SkepticProperties.Review review = skeptic.review();
        SkepticProperties.Ask ask = skeptic.ask();
        List<String> tools;
        try (InputStream contract = contract()) {
            tools = RunDirectories.askMcpTools(contract);
        }
        return new AskSettings(
                skeptic.runRoot().toAbsolutePath().normalize(),
                skeptic.reviewsDir(),
                review.mcpUrl() != null && !review.mcpUrl().isBlank()
                        ? review.mcpUrl()
                        : "http://127.0.0.1:" + port + "/mcp",
                ask.model(review),
                ask.effortOrDefault(),
                Set.copyOf(review.models()),
                ask.budgetOrDefault(),
                ask.maxDurationOrDefault(),
                tools);
    }

    /** No bean ({@code null}) when {@code claude} or the settings schema can't be found: ASK jobs are refused. */
    @Bean
    JobHandlers.@Nullable Registration askRegistration(
            SkepticProperties skeptic,
            ClaudeSetup setup,
            ObjectProvider<JobQueue> queue,
            PrSnapshots snapshots,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines,
            FindingQuery findingQuery,
            PendingEdits edits,
            FindingEvents history,
            Threads threads,
            AskSink sink,
            TokenIssuer tokens,
            JobEventStream events,
            Downtime downtime,
            DataSource dataSource,
            Clock clock,
            @org.springframework.beans.factory.annotation.Value("${server.port:7779}") int port,
            MigratedSchema migrated) {
        if (setup.claude().isEmpty()) {
            log.warn("{}: ASK jobs are refused", setup.unavailable());
            return null;
        }
        ReviewWiring.Claude claude = setup.claude().get();
        AskSettings settings;
        AskDirectoryBuilder directories;
        try {
            settings = settings(skeptic, port);
            directories = directories(skeptic);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the ask's run directory inputs", e);
        }
        AskHandler handler = new AskHandler(
                settings,
                new AskHandler.Ports(
                        ReviewSources.jobs(queue::getObject),
                        snapshots,
                        git,
                        findingQuery,
                        edits,
                        history,
                        AnchorService.create(git, diffs, lines),
                        threads,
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
                "ASK jobs registered: model {}, effort {}, at most {} USD a reply",
                settings.model(),
                settings.effort(),
                settings.budgetUsd());
        return new JobHandlers.Registration(JobType.ASK, handler);
    }

    /** The ask's run directory builder, with the settings schema the review uses. */
    private static AskDirectoryBuilder directories(SkepticProperties skeptic) throws IOException {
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
            return RunDirectories.askBuilder(schema, tools, ReviewWiring.writingStyle(writingStyle));
        }
    }

    private static InputStream contract() throws IOException {
        InputStream in = AskWiring.class.getClassLoader().getResourceAsStream(MCP_TOOLS);
        if (in == null) {
            throw new IOException(MCP_TOOLS + " is not on the classpath");
        }
        return in;
    }
}
