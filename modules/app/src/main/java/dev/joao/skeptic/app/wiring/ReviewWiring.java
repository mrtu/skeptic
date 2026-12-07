package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightLedgerGate;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.GitWiring.MainCloneLocation;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSettings;
import dev.joao.skeptic.workflows.review.ReviewSources;
import dev.joao.skeptic.workflows.review.ReviewSubmissions;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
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
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The {@code review} job (DESIGN §7, WF-2): the runner, the pre-flight gate, the run directory builder and the
 * handler, registered for {@link JobType#REVIEW}. Registered only when {@code claude} and the Claude settings schema
 * can be found: without them every review would fail, so the API refuses REVIEW jobs instead.
 *
 * <p>The MCP tools' {@link SubmissionSink} (FindingsWiring's {@code submissionSink}) is wrapped in
 * {@link ReviewSubmissions}, so each job's accepted findings are recorded for its merge.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReviewWiring.ReviewProperties.class)
public class ReviewWiring {

    /** Bean name of the findings store's submission port in {@code FindingsWiring}. */
    static final String SUBMISSION_SINK = "submissionSink";

    /**
     * {@code skeptic.review.*} and {@code skeptic.vertex.*}. Kept here until the coordinator moves them into
     * {@code SkepticProperties}.
     *
     * @param claudePath the {@code claude} executable. A bare name or absent means a search of {@code PATH}
     * @param settingsSchema {@code contracts/claude-settings.schema.json}, relative to the working directory by default
     * @param reviewsDir where review files are promoted ({@code pr-analysis/}), {@code skeptic.corpus-dir} by default
     * @param model model of review runs, {@code claude-opus-5-5} by default
     * @param effort effort of review runs, {@code high} by default
     * @param typeBudgetUsd per-call budget of a review (DESIGN §5.6), 20 by default
     * @param maxDuration a run is stopped after this long, and the job's MCP token lasts as long. 3 hours by default
     * @param mcpUrl the MCP endpoint claude connects to, {@code http://127.0.0.1:<server.port>/mcp} by default
     * @param vertexProject {@code ANTHROPIC_VERTEX_PROJECT_ID}
     * @param vertexRegion {@code CLOUD_ML_REGION}
     * @param userClaudeMd where the {@code ## Writing Style} section is read from at each run (DESIGN §7.5)
     * @param preflightLedger the pre-flight canary results, {@code <data-dir>/preflight.jsonl} by default
     * @param expectedMcpTools tools {@code system/init} must list, {@code mcp__skeptic__submit_finding} by default
     * @param extraEnvironment extra variables for claude, for tests (fake-claude's scenario)
     */
    @ConfigurationProperties("skeptic.review")
    public record ReviewProperties(
            @Nullable String claudePath,
            @Nullable Path settingsSchema,
            @Nullable Path reviewsDir,
            @Nullable String model,
            @Nullable String effort,
            @Nullable BigDecimal typeBudgetUsd,
            @Nullable Duration maxDuration,
            @Nullable String mcpUrl,
            @Nullable String vertexProject,
            @Nullable String vertexRegion,
            @Nullable Path userClaudeMd,
            @Nullable Path preflightLedger,
            @Nullable List<String> expectedMcpTools,
            @Nullable Map<String, String> extraEnvironment) {}

    /** Wraps the findings store's submission port so the review can merge exactly its own job's findings. */
    @Bean
    static BeanPostProcessor reviewSubmissionRecorder(ObjectProvider<DataSource> dataSource) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (SUBMISSION_SINK.equals(beanName) && bean instanceof SubmissionSink sink) {
                    return ReviewSubmissions.recording(sink, dataSource::getObject);
                }
                return bean;
            }
        };
    }

    @Bean
    ReviewRuns reviewRuns(DataSource dataSource, MigratedSchema migrated) {
        return ReviewRuns.sqlite(dataSource);
    }

    /** The recording of the sync that pinned a head, found through the queue (WF-1's run directories). */
    @Bean
    ReplaySource reviewReplaySource(ObjectProvider<JobQueue> queue, SkepticProperties skeptic) {
        return ReviewSources.replays(
                queue::getObject, skeptic.runRoot().toAbsolutePath().normalize());
    }

    /** No bean ({@code null}) when {@code claude} or the settings schema can't be found. */
    @Bean
    JobHandlers.@Nullable Registration reviewRegistration(
            ReviewProperties review,
            SkepticProperties skeptic,
            MainCloneLocation clone,
            ObjectProvider<JobQueue> queue,
            ReplaySource replays,
            PrSnapshots snapshots,
            FactsStore facts,
            GitObjects git,
            TokenIssuer tokens,
            JobEventStream events,
            ProcessRunner processes,
            DataSource dataSource,
            UlidGenerator ids,
            Clock clock,
            @org.springframework.beans.factory.annotation.Value("${server.port:7779}") int port,
            MigratedSchema migrated) {
        Optional<Path> claude = WorkflowsWiring.resolve(
                review.claudePath(), "claude", name -> WorkflowsWiring.findExecutable(name, System.getenv("PATH")));
        if (claude.isEmpty()) {
            log.warn("claude not found (skeptic.review.claude-path or PATH): REVIEW jobs are refused");
            return null;
        }
        Path schema = (review.settingsSchema() != null
                        ? review.settingsSchema()
                        : Path.of("contracts/claude-settings.schema.json"))
                .toAbsolutePath()
                .normalize();
        if (!Files.isRegularFile(schema)) {
            log.warn(
                    "Claude settings schema not found at {} (skeptic.review.settings-schema): REVIEW jobs are refused",
                    schema);
            return null;
        }
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath();
        Duration maxDuration = review.maxDuration() != null ? review.maxDuration() : Duration.ofHours(3);
        ClaudeSettings claudeSettings = new ClaudeSettings(
                claude.get(),
                home,
                orDefault(review.vertexProject(), "cmp-opal-dev-tbon"),
                orDefault(review.vertexRegion(), "global"),
                review.extraEnvironment() != null ? review.extraEnvironment() : Map.of());
        Path ledger = review.preflightLedger() != null
                ? review.preflightLedger()
                : skeptic.dataDir().resolve("preflight.jsonl");
        PreflightLedgerGate gate = new PreflightLedgerGate(
                PreflightLedger.file(ledger.toAbsolutePath()),
                () -> CliIdentity.cliVersion(processes, claude.get(), home),
                CliIdentity.settingsTemplateHash());
        RunnerOptions defaults = RunnerOptions.defaults();
        ClaudeRunner runner = new ClaudeRunner(
                processes,
                clock,
                claudeSettings,
                gate,
                new RunnerOptions(
                        defaults.terminateGrace(),
                        defaults.expansionTimeout(),
                        defaults.canarySettle(),
                        maxDuration,
                        PriceTable.defaults()));

        Path writingStyleSource =
                review.userClaudeMd() != null ? review.userClaudeMd() : home.resolve(".claude-optz/CLAUDE.md");
        RunDirectoryBuilder runDirectories = (spec, gitObjects, buildClock) -> {
            try (InputStream settingsSchema = Files.newInputStream(schema);
                    InputStream tools = mcpToolsContract()) {
                return RunDirectories.builder(settingsSchema, tools, writingStyle(writingStyleSource))
                        .build(spec, gitObjects, buildClock);
            } catch (IOException e) {
                return new RunDirectoryResult.Invalid(
                        List.of("cannot read the run directory inputs: " + e.getMessage()));
            }
        };

        ReviewSettings settings = new ReviewSettings(
                skeptic.runRoot().toAbsolutePath().normalize(),
                skeptic.skillDir().toAbsolutePath().normalize(),
                (review.reviewsDir() != null ? review.reviewsDir() : skeptic.corpusDir())
                        .toAbsolutePath()
                        .normalize(),
                clone.path(),
                clone.githubUrl(),
                orDefault(review.mcpUrl(), "http://127.0.0.1:" + port + "/mcp"),
                orDefault(review.model(), "claude-opus-5-5"),
                orDefault(review.effort(), "high"),
                review.typeBudgetUsd() != null ? review.typeBudgetUsd() : ReviewSettings.DEFAULT_TYPE_BUDGET,
                maxDuration,
                featureKeys(skeptic),
                review.expectedMcpTools() != null
                        ? review.expectedMcpTools()
                        : List.of("mcp__skeptic__submit_finding"));
        ReviewHandler handler = new ReviewHandler(
                settings,
                new ReviewHandler.Ports(
                        ReviewSources.jobs(queue::getObject),
                        snapshots,
                        facts,
                        git,
                        replays,
                        runDirectories,
                        runner,
                        gate,
                        tokens,
                        // The user's own lint script, never the run's copy (DESIGN §14.2)
                        new ReviewLint(settings.skillDir(), processes),
                        FindingsModule.merger(dataSource, ids),
                        FindingsModule.promoter(),
                        events,
                        processes,
                        dataSource,
                        clock));
        return new JobHandlers.Registration(JobType.REVIEW, handler);
    }

    /** {@code core} always, plus the flags of the tool groups the addendum knows that are switched on. */
    static Set<String> featureKeys(SkepticProperties skeptic) {
        Set<String> keys = new LinkedHashSet<>();
        keys.add("core");
        for (String key : List.of("navigation", "impact", "overlay")) {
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
