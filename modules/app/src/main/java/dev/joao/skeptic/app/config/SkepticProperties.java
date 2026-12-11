package dev.joao.skeptic.app.config;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Application settings, bound from {@code skeptic.*} and checked when the app starts: a bad value stops the start
 * with a message that names the property.
 *
 * @param dataDir where {@code skeptic.db}, {@code index.db}, the main clone and run directories live
 * @param runRoot where per-job run directories are created
 * @param skillDir the directory containing the code-review skill
 * @param corpusDir directory with review file corpus for testing
 * @param netspringClone path to the main netspring clone
 * @param costCap maximum spend per PR head
 * @param features feature flags (IMPLEMENTATION §5). Unfinished user-visible features merge switched off
 * @param security security settings including CSP
 * @param git {@code skeptic.git.*}, defaults applied
 * @param sync {@code skeptic.sync.*}
 * @param mcp {@code skeptic.mcp.*}, defaults applied
 * @param review {@code skeptic.review.*}
 * @param vertex {@code skeptic.vertex.*}
 * @param ask {@code skeptic.ask.*}: an agent's reply on a finding thread (THR-5)
 */
@ConfigurationProperties("skeptic")
public record SkepticProperties(
        Path dataDir,
        Path runRoot,
        Path skillDir,
        Path corpusDir,
        Path netspringClone,
        BigDecimal costCap,
        Map<String, Boolean> features,
        Security security,
        Git git,
        Sync sync,
        Mcp mcp,
        Review review,
        Vertex vertex,
        Ask ask) {

    /** The repository Skeptic's main clone fetches from by default. */
    public static final String NETSPRING_URL = "https://github.com/netspringio/netspring";

    @ConstructorBinding
    public SkepticProperties(
            Path dataDir,
            Path runRoot,
            Path skillDir,
            Path corpusDir,
            Path netspringClone,
            BigDecimal costCap,
            Map<String, Boolean> features,
            Security security,
            @DefaultValue Git git,
            @DefaultValue Sync sync,
            @DefaultValue Mcp mcp,
            @DefaultValue Review review,
            @DefaultValue Vertex vertex,
            @DefaultValue Ask ask) {
        if (dataDir == null) {
            throw new IllegalArgumentException("skeptic.data-dir is required");
        }
        if (runRoot == null) {
            throw new IllegalArgumentException("skeptic.run-root is required");
        }
        if (skillDir == null) {
            throw new IllegalArgumentException("skeptic.skill-dir is required");
        }
        if (corpusDir == null) {
            throw new IllegalArgumentException("skeptic.corpus-dir is required");
        }
        if (netspringClone == null) {
            throw new IllegalArgumentException("skeptic.netspring-clone is required");
        }
        if (costCap == null) {
            throw new IllegalArgumentException("skeptic.cost-cap is required");
        }
        if (costCap.signum() <= 0) {
            throw new IllegalArgumentException("skeptic.cost-cap must be positive");
        }
        if (security == null || security.contentSecurityPolicy() == null) {
            throw new IllegalArgumentException("skeptic.security.content-security-policy is required");
        }
        this.dataDir = dataDir;
        this.runRoot = runRoot;
        this.skillDir = skillDir;
        this.corpusDir = corpusDir;
        this.netspringClone = netspringClone;
        this.costCap = costCap;
        this.features = features == null ? Map.of() : Map.copyOf(features);
        this.security = security;
        Git rawGit = git == null ? new Git(null, null) : git;
        this.git = new Git(
                rawGit.mainClone() != null ? rawGit.mainClone() : dataDir.resolve("repo"),
                rawGit.githubUrl() != null ? rawGit.githubUrl() : NETSPRING_URL);
        this.sync = sync == null ? new Sync(null, null, null) : sync;
        this.mcp = mcp == null ? Mcp.defaults() : mcp;
        this.review = review == null ? Review.none() : review;
        this.vertex = vertex == null ? new Vertex(null, null) : vertex;
        this.ask = ask == null ? Ask.none() : ask;
        String askModel = this.ask.model(this.review);
        if (!this.review.models().contains(askModel)) {
            throw new IllegalArgumentException("skeptic.ask.model must be one of skeptic.review.model and"
                    + " skeptic.review.allowed-models " + this.review.models() + ": " + askModel);
        }
    }

    /** The settings without the ask section, which takes its defaults. */
    public SkepticProperties(
            Path dataDir,
            Path runRoot,
            Path skillDir,
            Path corpusDir,
            Path netspringClone,
            BigDecimal costCap,
            Map<String, Boolean> features,
            Security security,
            Git git,
            Sync sync,
            Mcp mcp,
            Review review,
            Vertex vertex) {
        this(
                dataDir,
                runRoot,
                skillDir,
                corpusDir,
                netspringClone,
                costCap,
                features,
                security,
                git,
                sync,
                mcp,
                review,
                vertex,
                Ask.none());
    }

    /** The settings without the sections that have defaults, as tests build them. */
    public SkepticProperties(
            Path dataDir,
            Path runRoot,
            Path skillDir,
            Path corpusDir,
            Path netspringClone,
            BigDecimal costCap,
            @Nullable Map<String, Boolean> features,
            Security security) {
        this(
                dataDir,
                runRoot,
                skillDir,
                corpusDir,
                netspringClone,
                costCap,
                features == null ? Map.of() : features,
                security,
                new Git(null, null),
                new Sync(null, null, null),
                Mcp.defaults(),
                Review.none(),
                new Vertex(null, null),
                Ask.none());
    }

    /**
     * Where review files live ({@code pr-analysis/}): {@code skeptic.review.reviews-dir}, else
     * {@code skeptic.corpus-dir}, absolute. Reviews are promoted there and sync reads the previous review there.
     */
    public Path reviewsDir() {
        return (review.reviewsDir() != null ? review.reviewsDir() : corpusDir)
                .toAbsolutePath()
                .normalize();
    }

    public record Security(String contentSecurityPolicy) {
        public Security {
            if (contentSecurityPolicy == null || contentSecurityPolicy.isBlank()) {
                throw new IllegalArgumentException("content-security-policy must not be blank");
            }
        }
    }

    /**
     * Skeptic's own main clone (DESIGN §6.1, §9.1), never the user's netspring clone.
     *
     * @param mainClone {@code <data-dir>/repo} by default
     * @param githubUrl the repository the main clone fetches from, an {@code https} URL
     */
    public record Git(@Nullable Path mainClone, @Nullable String githubUrl) {
        public Git {
            if (githubUrl != null && !isUrl(githubUrl, "https")) {
                throw new IllegalArgumentException("skeptic.git.github-url must be an https URL: " + githubUrl);
            }
        }

        /** The main clone, absolute. Always set once bound. */
        public Path mainClonePath() {
            if (mainClone == null) {
                throw new IllegalStateException("skeptic.git.main-clone has no default yet");
            }
            return mainClone.toAbsolutePath().normalize();
        }

        /** The fetch URL. Always set once bound. */
        public String url() {
            return githubUrl != null ? githubUrl : NETSPRING_URL;
        }
    }

    /**
     * The CLIs sync records.
     *
     * @param ghPath the real {@code gh}. A bare name or absent means a search of {@code PATH} for {@code gh}
     * @param linearPath the real {@code linear}, searched on {@code PATH} the same way. Optional
     * @param recorderClasspath classpath for the recorder wrappers, this JVM's classpath by default
     */
    public record Sync(
            @Nullable String ghPath,
            @Nullable String linearPath,
            @Nullable String recorderClasspath) {
        public Sync {
            notBlankIfSet(ghPath, "skeptic.sync.gh-path");
            notBlankIfSet(linearPath, "skeptic.sync.linear-path");
            notBlankIfSet(recorderClasspath, "skeptic.sync.recorder-classpath");
        }
    }

    /**
     * Limits of the MCP transport.
     *
     * @param maxRequestSize larger request bodies get 413 without being parsed
     * @param callTimeout how long one tool call may run before the agent gets a {@code timeout} tool error
     * @param maxConcurrentCalls tool calls running at once, across all tokens. More get a {@code busy} tool error
     * @param maxCallsPerToken tool calls one job's token may have running at once, so one job's slow calls leave
     *     slots for the others
     */
    public record Mcp(
            @DefaultValue("1MB") DataSize maxRequestSize,
            @DefaultValue("30s") Duration callTimeout,
            @DefaultValue("8") int maxConcurrentCalls,
            @DefaultValue("4") int maxCallsPerToken) {
        public Mcp {
            if (maxRequestSize.toBytes() <= 0 || maxRequestSize.toBytes() > Integer.MAX_VALUE - 1) {
                throw new IllegalArgumentException("skeptic.mcp.max-request-size must be between 1 byte and 2 GB");
            }
            if (callTimeout.isNegative() || callTimeout.isZero()) {
                throw new IllegalArgumentException("skeptic.mcp.call-timeout must be positive");
            }
            if (maxConcurrentCalls < 1) {
                throw new IllegalArgumentException("skeptic.mcp.max-concurrent-calls must be at least 1");
            }
            if (maxCallsPerToken < 1 || maxCallsPerToken > maxConcurrentCalls) {
                throw new IllegalArgumentException(
                        "skeptic.mcp.max-calls-per-token must be between 1 and skeptic.mcp.max-concurrent-calls");
            }
        }

        public static Mcp defaults() {
            return new Mcp(DataSize.ofMegabytes(1), Duration.ofSeconds(30), 8, 4);
        }
    }

    /**
     * Review runs. Absent values take the defaults {@code ReviewWiring} documents.
     *
     * @param claudePath the {@code claude} executable. A bare name or absent means a search of {@code PATH}
     * @param settingsSchema {@code contracts/claude-settings.schema.json}
     * @param reviewsDir where review files are promoted ({@code pr-analysis/})
     * @param model model of review runs
     * @param effort effort of review runs, {@code low}, {@code medium}, {@code high}, {@code xhigh} or {@code max}
     * @param typeBudgetUsd per-call budget of a review (DESIGN §5.6), positive
     * @param maxDuration a run is stopped after this long, positive
     * @param mcpUrl the MCP endpoint claude connects to, an {@code http} URL on a loopback host
     * @param vertexProject {@code ANTHROPIC_VERTEX_PROJECT_ID}, superseded by {@code skeptic.vertex.project}
     * @param vertexRegion {@code CLOUD_ML_REGION}, superseded by {@code skeptic.vertex.region}
     * @param userClaudeMd where the {@code ## Writing Style} section is read from at each run (DESIGN §7.5)
     * @param preflightLedger the pre-flight canary results
     * @param expectedMcpTools tools {@code system/init} must list
     * @param extraEnvironment extra variables for claude, for tests
     * @param allowedModels the models a job's params may name, besides {@code model}
     * @param preflightAtStartUp run the pre-flight canary at start-up when the ledger has no result for the installed
     *     CLI and settings template. Off by default, so no test context starts {@code claude}.
     *     {@code ops/install.sh} turns it on
     */
    public record Review(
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
            @Nullable Map<String, String> extraEnvironment,
            @Nullable List<String> allowedModels,
            @Nullable Boolean preflightAtStartUp) {

        private static final Pattern EFFORT = Pattern.compile("low|medium|high|xhigh|max");

        public Review {
            notBlankIfSet(claudePath, "skeptic.review.claude-path");
            notBlankIfSet(model, "skeptic.review.model");
            if (effort != null && !EFFORT.matcher(effort).matches()) {
                throw new IllegalArgumentException(
                        "skeptic.review.effort must be low, medium, high, xhigh or max: " + effort);
            }
            if (typeBudgetUsd != null && typeBudgetUsd.signum() <= 0) {
                throw new IllegalArgumentException("skeptic.review.type-budget-usd must be positive");
            }
            if (maxDuration != null && (maxDuration.isNegative() || maxDuration.isZero())) {
                throw new IllegalArgumentException("skeptic.review.max-duration must be positive");
            }
            if (mcpUrl != null && !isLoopbackHttp(mcpUrl)) {
                throw new IllegalArgumentException(
                        "skeptic.review.mcp-url must be an http URL on 127.0.0.1 or localhost: " + mcpUrl);
            }
            notBlankIfSet(vertexProject, "skeptic.review.vertex-project");
            notBlankIfSet(vertexRegion, "skeptic.review.vertex-region");
            expectedMcpTools = expectedMcpTools == null ? null : List.copyOf(expectedMcpTools);
            extraEnvironment = extraEnvironment == null ? null : Map.copyOf(extraEnvironment);
            if (allowedModels != null) {
                allowedModels.forEach(m -> notBlankIfSet(m, "skeptic.review.allowed-models"));
                allowedModels = List.copyOf(allowedModels);
            }
        }

        static Review none() {
            return new Review(
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        /** Whether the start-up canary is switched on. */
        public boolean preflightAtStartUpEnabled() {
            return Boolean.TRUE.equals(preflightAtStartUp);
        }

        /** The model of a review whose params name none. */
        public static final String DEFAULT_MODEL = "claude-opus-5-5";

        /** The effort of a review whose params name none. */
        public static final String DEFAULT_EFFORT = "high";

        /** The effort values {@code claude} accepts, in increasing order. */
        public static final List<String> EFFORTS = List.of("low", "medium", "high", "xhigh", "max");

        /** The per-call budget of a review when none is set (DESIGN §5.6). */
        public static final BigDecimal DEFAULT_BUDGET_USD = new BigDecimal("20");

        /** The model of a review whose params name none. */
        public String modelOrDefault() {
            return model != null ? model : DEFAULT_MODEL;
        }

        /** The effort of a review whose params name none. */
        public String effortOrDefault() {
            return effort != null ? effort : DEFAULT_EFFORT;
        }

        /** The models a review's params may name: the default first, then the other allowed ones, sorted. */
        public List<String> models() {
            java.util.Set<String> others = new java.util.TreeSet<>(allowedModels == null ? List.of() : allowedModels);
            others.remove(modelOrDefault());
            List<String> all = new java.util.ArrayList<>();
            all.add(modelOrDefault());
            all.addAll(others);
            return List.copyOf(all);
        }

        /** The efforts a review's params may name: the default first, then the others in increasing order. */
        public List<String> efforts() {
            List<String> all = new java.util.ArrayList<>();
            all.add(effortOrDefault());
            EFFORTS.stream().filter(e -> !e.equals(effortOrDefault())).forEach(all::add);
            return List.copyOf(all);
        }

        /** The per-call budget of a review. */
        public BigDecimal budgetUsd() {
            return typeBudgetUsd != null ? typeBudgetUsd : DEFAULT_BUDGET_USD;
        }
    }

    /**
     * An agent's reply on a finding thread, an {@code ASK} job (finding-threads §2.2, §8, the user's decisions). Absent
     * values take the defaults below, which {@code AskWiring} gives the job and {@code /api/meta} serves.
     *
     * @param model the reply's model, one of the review's ({@code skeptic.review.model} and {@code allowed-models}).
     *     Default the review's model
     * @param effort {@code low}, {@code medium}, {@code high}, {@code xhigh} or {@code max}. Default {@code medium}
     * @param budgetUsd the most one reply may spend, positive. Default 2. A reply gets the lesser of this and what
     *     remains under the PR head's cap
     * @param maxDuration a reply's longest run time, positive, the Mac's sleep not counted. Default 5 minutes
     */
    public record Ask(
            @Nullable String model,
            @Nullable String effort,
            @Nullable BigDecimal budgetUsd,
            @Nullable Duration maxDuration) {

        /** The user's choice (finding-threads, Decisions): replies at medium effort. */
        public static final String DEFAULT_EFFORT = "medium";

        /** The user's choice (finding-threads, Decisions): at most 2 USD per reply. */
        public static final BigDecimal DEFAULT_BUDGET_USD = new BigDecimal("2");

        /** A reply's longest run (finding-threads §2.1). */
        public static final Duration DEFAULT_MAX_DURATION = Duration.ofMinutes(5);

        public Ask {
            notBlankIfSet(model, "skeptic.ask.model");
            if (effort != null && !Review.EFFORTS.contains(effort)) {
                throw new IllegalArgumentException(
                        "skeptic.ask.effort must be low, medium, high, xhigh or max: " + effort);
            }
            if (budgetUsd != null && budgetUsd.signum() <= 0) {
                throw new IllegalArgumentException("skeptic.ask.budget-usd must be positive: " + budgetUsd);
            }
            if (maxDuration != null && (maxDuration.isNegative() || maxDuration.isZero())) {
                throw new IllegalArgumentException("skeptic.ask.max-duration must be positive: " + maxDuration);
            }
        }

        static Ask none() {
            return new Ask(null, null, null, null);
        }

        /** The reply's model: {@code skeptic.ask.model}, else the review's. */
        public String model(Review review) {
            return model != null ? model : review.modelOrDefault();
        }

        /** The reply's effort. */
        public String effortOrDefault() {
            return effort != null ? effort : DEFAULT_EFFORT;
        }

        /** The most one reply may spend. */
        public BigDecimal budgetOrDefault() {
            return budgetUsd != null ? budgetUsd : DEFAULT_BUDGET_USD;
        }

        /** A reply's longest run time. */
        public Duration maxDurationOrDefault() {
            return maxDuration != null ? maxDuration : DEFAULT_MAX_DURATION;
        }
    }

    /**
     * Vertex AI, where claude sends its requests.
     *
     * @param project {@code ANTHROPIC_VERTEX_PROJECT_ID}
     * @param region {@code CLOUD_ML_REGION}, for example {@code global} or {@code us-east5}
     */
    public record Vertex(@Nullable String project, @Nullable String region) {
        private static final Pattern PROJECT = Pattern.compile("[a-z][a-z0-9-]{4,28}[a-z0-9]");
        private static final Pattern REGION = Pattern.compile("global|[a-z]+-[a-z]+[0-9]+");

        public Vertex {
            if (project != null && !PROJECT.matcher(project).matches()) {
                throw new IllegalArgumentException(
                        "skeptic.vertex.project is not a Google Cloud project id: " + project);
            }
            if (region != null && !REGION.matcher(region).matches()) {
                throw new IllegalArgumentException("skeptic.vertex.region is not a Vertex region: " + region);
            }
        }
    }

    private static void notBlankIfSet(@Nullable String value, String property) {
        if (value != null && value.isBlank()) {
            throw new IllegalArgumentException(property + " must not be blank");
        }
    }

    private static boolean isUrl(String value, String scheme) {
        try {
            URI uri = new URI(value);
            return scheme.equals(uri.getScheme()) && uri.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static boolean isLoopbackHttp(String value) {
        try {
            URI uri = new URI(value);
            return "http".equals(uri.getScheme())
                    && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()));
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
