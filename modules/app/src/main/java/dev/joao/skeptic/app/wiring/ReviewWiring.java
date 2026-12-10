package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightLedgerGate;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.wiring.GitWiring.MainCloneLocation;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.export.ExportBeforeReview;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSettings;
import dev.joao.skeptic.workflows.review.ReviewSources;
import dev.joao.skeptic.workflows.since.CommitLog;
import dev.joao.skeptic.workflows.since.SinceLastReviews;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The {@code review} job (DESIGN §7, WF-2): the runner, the pre-flight gate, the run directory builder and the
 * handler, registered for {@link JobType#REVIEW}. Registered only when {@code claude} can be found and the Claude
 * settings schema read: without them every review would fail, so the API refuses REVIEW jobs instead. The schema is
 * the copy bundled in the {@code ai} module unless {@code skeptic.review.settings-schema} names a file, so the
 * installed app needs nothing from the repository (FIX-6 C1).
 *
 * <p>At start-up, review runs a previous process left {@code RUNNING} are marked {@code INTERRUPTED}, so they can
 * be resumed (FIX-6 W3).
 *
 * <p>Settings come from {@code SkepticProperties.review()} and {@code .vertex()}. The review's {@link ClaudeRunner}
 * is a {@link JobsWiring.ProcessOwner}, closed when the app stops.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class ReviewWiring {

    /**
     * {@code claude} and everything a run of it needs, shared by the review handler and the pre-flight canary.
     *
     * @param claude empty when {@code claude} or the settings schema can't be found, with the reason
     */
    public record ClaudeSetup(Optional<Claude> claude, String unavailable) {}

    /**
     * A usable {@code claude}.
     *
     * @param runner the review runs' runner, behind the pre-flight gate
     * @param runDirectories builds run directories with the review settings template and the schema in use
     * @param ledger the pre-flight results the gate reads
     */
    public record Claude(
            Path executable,
            ClaudeRunner runner,
            ClaudeSettings settings,
            RunnerOptions options,
            PreflightLedger ledger,
            PreflightGate gate,
            RunDirectoryBuilder runDirectories,
            String schemaSource) {}

    @Bean
    ReviewRuns reviewRuns(DataSource dataSource, FindingQuery findings, MigratedSchema migrated) {
        return ReviewRuns.sqlite(dataSource, findings);
    }

    /**
     * Stops every review run when the app stops (DESIGN §5.5), once the queue has marked their jobs INTERRUPTED and
     * at most {@code StopProcessesOnClose.QUEUE_HEAD_START} after it began closing.
     */
    @Bean
    JobsWiring.ProcessOwner reviewRunnerOwner(ClaudeSetup setup) {
        return () -> setup.claude().ifPresent(c -> c.runner().close());
    }

    /** The recording of the sync that pinned a head, found through the queue (WF-1's run directories). */
    @Bean
    ReplaySource reviewReplaySource(ObjectProvider<JobQueue> queue, SkepticProperties skeptic) {
        return ReviewSources.replays(
                queue::getObject, skeptic.runRoot().toAbsolutePath().normalize());
    }

    /** {@code claude}, the settings schema, the pre-flight gate and the run directory builder, if usable. */
    @Bean
    ClaudeSetup claudeSetup(SkepticProperties skeptic, ProcessRunner processes, Clock clock) {
        SkepticProperties.Review review = skeptic.review();
        SkepticProperties.Vertex vertex = skeptic.vertex();
        Optional<Path> claude = WorkflowsWiring.resolve(
                review.claudePath(), "claude", name -> WorkflowsWiring.findExecutable(name, System.getenv("PATH")));
        if (claude.isEmpty()) {
            return new ClaudeSetup(Optional.empty(), "claude not found (skeptic.review.claude-path or PATH)");
        }
        Path configuredSchema = review.settingsSchema() != null
                ? review.settingsSchema().toAbsolutePath().normalize()
                : null;
        if (configuredSchema != null && !Files.isRegularFile(configuredSchema)) {
            return new ClaudeSetup(
                    Optional.empty(),
                    "Claude settings schema not found at " + configuredSchema + " (skeptic.review.settings-schema)");
        }
        String schemaSource = configuredSchema != null
                ? configuredSchema.toString()
                : "classpath:" + RunDirectories.SETTINGS_SCHEMA_RESOURCE;
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath();
        Duration maxDuration = review.maxDuration() != null ? review.maxDuration() : Duration.ofHours(3);
        ClaudeSettings claudeSettings = new ClaudeSettings(
                claude.get(),
                home,
                orDefault(vertex.project(), orDefault(review.vertexProject(), "cmp-opal-dev-tbon")),
                orDefault(vertex.region(), orDefault(review.vertexRegion(), "global")),
                review.extraEnvironment() != null ? review.extraEnvironment() : Map.of());
        Path ledgerFile = review.preflightLedger() != null
                ? review.preflightLedger()
                : skeptic.dataDir().resolve("preflight.jsonl");
        PreflightLedger ledger = PreflightLedger.file(ledgerFile.toAbsolutePath());
        PreflightLedgerGate gate = new PreflightLedgerGate(
                ledger,
                () -> CliIdentity.cliVersion(processes, claude.get(), home),
                CliIdentity.settingsTemplateHash());
        RunnerOptions defaults = RunnerOptions.defaults();
        RunnerOptions options = new RunnerOptions(
                defaults.terminateGrace(), defaults.expansionTimeout(), maxDuration, PriceTable.defaults());
        Path writingStyleSource =
                review.userClaudeMd() != null ? review.userClaudeMd() : home.resolve(".claude-optz/CLAUDE.md");
        RunDirectoryBuilder runDirectories = (spec, gitObjects, buildClock) -> {
            try (InputStream settingsSchema = configuredSchema != null
                            ? Files.newInputStream(configuredSchema)
                            : RunDirectories.settingsSchema();
                    InputStream tools = mcpToolsContract()) {
                return RunDirectories.builder(settingsSchema, tools, writingStyle(writingStyleSource))
                        .build(spec, gitObjects, buildClock);
            } catch (IOException e) {
                return new RunDirectoryResult.Invalid(
                        List.of("cannot read the run directory inputs: " + e.getMessage()));
            }
        };
        return new ClaudeSetup(
                Optional.of(new Claude(
                        claude.get(),
                        new ClaudeRunner(processes, clock, claudeSettings, gate, options),
                        claudeSettings,
                        options,
                        ledger,
                        gate,
                        runDirectories,
                        schemaSource)),
                "");
    }

    /**
     * What changed since a PR's previous review (UX §3.4): read by the review handler for a re-review's addendum and
     * by {@code GET /api/prs/{n}/since}, whether or not {@code claude} is usable. Commits come from {@code git log} in
     * the main clone, prior findings' anchors are re-mapped with FIN-2's anchor service.
     */
    @Bean
    SinceLastReviews sinceLastReviews(
            SkepticProperties skeptic,
            MainCloneLocation clone,
            ProcessRunner processes,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines,
            RebaseVerdicts verdicts,
            FindingQuery findings) {
        return new SinceLastReviews(new SinceLastReviews.Ports(
                skeptic.reviewsDir(),
                CommitLog.git(processes, clone.path(), System.getenv()),
                diffs,
                git,
                AnchorService.create(git, diffs, lines),
                verdicts,
                findings::findings));
    }

    /** No bean ({@code null}) when {@code claude} or the settings schema can't be found. */
    @Bean
    JobHandlers.@Nullable Registration reviewRegistration(
            SkepticProperties skeptic,
            ClaudeSetup setup,
            MainCloneLocation clone,
            ObjectProvider<JobQueue> queue,
            ReplaySource replays,
            PrSnapshots snapshots,
            FactsStore facts,
            GitObjects git,
            FindingQuery findingQuery,
            Optional<SubmissionSink> submissionSink,
            Optional<DiffSource> diffSource,
            McpWiring.Ports mcpPorts,
            McpJson mcpJson,
            TokenIssuer tokens,
            JobEventStream events,
            ProcessRunner processes,
            DataSource dataSource,
            UlidGenerator ids,
            Clock clock,
            LineMapper lines,
            ExportWiring.ReviewExport reviewExport,
            SinceLastReviews since,
            @org.springframework.beans.factory.annotation.Value("${server.port:7779}") int port,
            MigratedSchema migrated) {
        if (setup.claude().isEmpty()) {
            log.warn("{}: REVIEW jobs are refused", setup.unavailable());
            return null;
        }
        Claude claude = setup.claude().get();
        SkepticProperties.Review review = skeptic.review();
        List<String> serverTools =
                review.expectedMcpTools() != null ? review.expectedMcpTools() : serverTools(mcpPorts, mcpJson);

        ReviewSettings settings = new ReviewSettings(
                skeptic.runRoot().toAbsolutePath().normalize(),
                skeptic.skillDir().toAbsolutePath().normalize(),
                skeptic.reviewsDir(),
                clone.path(),
                clone.githubUrl(),
                orDefault(review.mcpUrl(), "http://127.0.0.1:" + port + "/mcp"),
                orDefault(review.model(), "claude-opus-5-5"),
                orDefault(review.effort(), "high"),
                review.allowedModels() != null ? Set.copyOf(review.allowedModels()) : Set.of(),
                review.typeBudgetUsd() != null ? review.typeBudgetUsd() : ReviewSettings.DEFAULT_TYPE_BUDGET,
                claude.options().maxDuration(),
                featureKeys(skeptic),
                serverTools);
        ReviewHandler handler = new ReviewHandler(
                settings,
                new ReviewHandler.Ports(
                        ReviewSources.jobs(queue::getObject),
                        snapshots,
                        facts,
                        git,
                        replays,
                        claude.runDirectories(),
                        claude.runner(),
                        claude.gate(),
                        tokens,
                        // The user's own lint script, never the run's copy (DESIGN §14.2)
                        new ReviewLint(settings.skillDir(), processes),
                        // FIN-2's anchoring for findings only in the file, and remapping on a re-review
                        FindingsModule.merger(
                                dataSource,
                                ids,
                                AnchorService.create(
                                        git,
                                        diffSource.orElseThrow(
                                                () -> new IllegalStateException("no DiffSource for the merger")),
                                        lines)),
                        findingQuery,
                        // The findings bean pair: FindingsWiring makes the sink with the query
                        submissionSink.orElseThrow(
                                () -> new IllegalStateException("no SubmissionSink with the FindingQuery")),
                        FindingsModule.promoter(),
                        events,
                        processes,
                        dataSource,
                        clock),
                // A re-review is told what changed since the previous review (UX §3.4)
                since);
        // The runs left RUNNING are marked once the queue exists and before it starts, by reviewStartUp
        log.info("REVIEW jobs registered: claude {}, settings schema {}", claude.executable(), claude.schemaSource());
        // Pending edits are exported first, under the PR writer lock the review holds (DESIGN §7.8 step 2, WF-3)
        return new JobHandlers.Registration(JobType.REVIEW, reviewExport.wrap(handler));
    }

    /**
     * Marks the review runs the previous process never finished, once every bean exists and before the queue starts
     * (JobsWiring starts it with the context's lifecycle): no review runs yet, so a RUNNING run is one that process
     * left. The start-up settles the job row of each run it decided through {@link JobQueue#settle} (wave 4 review,
     * F9-3): a run merged at start {@code SUCCEEDED}, one whose promoted file changed {@code NEEDS_ATTENTION}. It
     * can't run in {@link #reviewRegistration}: the queue is built from the registrations.
     */
    @Bean
    SmartInitializingSingleton reviewStartUp(ObjectProvider<JobHandlers> handlers, ObjectProvider<JobQueue> queue) {
        return () -> handlers.getObject()
                .handler(JobType.REVIEW)
                .flatMap(ReviewWiring::reviewHandler)
                .ifPresent(review -> review.markInterruptedRuns(queue.getObject()::settle));
    }

    /** The review handler behind the export a review runs first. */
    static Optional<ReviewHandler> reviewHandler(JobHandler registered) {
        JobHandler handler = registered instanceof ExportBeforeReview export ? export.review() : registered;
        return handler instanceof ReviewHandler review ? Optional.of(review) : Optional.empty();
    }

    /**
     * Every tool the {@code skeptic} MCP server serves, as {@code system/init} names them
     * ({@code mcp__skeptic__<tool>}): the review's start-up check expects exactly these (FIX-4). Empty when the
     * server has no tools, in which case {@code /mcp} answers 503 and every review aborts anyway. With the code
     * intelligence beans the nine navigation tools are among them.
     */
    static List<String> serverTools(McpWiring.Ports ports, McpJson json) {
        return McpWiring.tools(ports, json)
                .map(registry -> registry.listTools().stream()
                        .sorted()
                        .map(name -> "mcp__" + StartupExpectations.MCP_SERVER + "__" + name)
                        .toList())
                .orElse(List.of());
    }

    /**
     * {@code core} always, plus the flags of the tool groups the addendum knows that are switched on. Navigation is on
     * by the same predicate that serves its tools ({@link McpWiring#navigation}: absent is on), so the addendum names
     * exactly the tools served (wave M3b review, NX-2). {@code impact} and {@code overlay} have no tools yet and stay
     * off unless set.
     */
    static Set<String> featureKeys(SkepticProperties skeptic) {
        Set<String> keys = new LinkedHashSet<>();
        keys.add("core");
        if (McpWiring.navigation(skeptic)) {
            keys.add("navigation");
        }
        for (String key : List.of("impact", "overlay")) {
            if (Boolean.TRUE.equals(skeptic.features().get(key))) {
                keys.add(key);
            }
        }
        return keys;
    }

    /** The {@code ## Writing Style} section of the user's CLAUDE.md, or empty (DESIGN §7.5 item 9). */
    static String writingStyle(Path claudeMd) {
        if (!Files.isRegularFile(claudeMd)) {
            return "";
        }
        try {
            List<String> lines = Files.readAllLines(claudeMd, StandardCharsets.UTF_8);
            StringBuilder out = new StringBuilder();
            boolean in = false;
            for (String line : lines) {
                if (line.startsWith("## ")) {
                    if (in) {
                        break;
                    }
                    in = line.strip().equals("## Writing Style");
                }
                if (in) {
                    out.append(line).append('\n');
                }
            }
            return out.toString().strip();
        } catch (IOException e) {
            return "";
        }
    }

    private static InputStream mcpToolsContract() throws IOException {
        InputStream in = ReviewWiring.class.getClassLoader().getResourceAsStream("mcp/mcp-tools.json");
        if (in == null) {
            throw new IOException("mcp/mcp-tools.json is not on the classpath");
        }
        return in;
    }

    private static String orDefault(@Nullable String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
