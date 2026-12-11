package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.VerifierVerdict;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseJson;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * The plans the analyse job stores (V020): one per (PR, head) in {@code analyse_plan}, its units in
 * {@code review_unit}. A PR's plans for older heads stay, so {@link #latest} still reads one while a new head waits for
 * its analysis. Ids, paths and SHAs are stored as plain strings.
 *
 * <p>The {@link PlanSource} of the app (APP-7 serves {@code /api/prs/{n}/units} from it) and of the {@code plan} and
 * {@code unit} MCP tools, which also read the index sides through {@link PlanTools.PlanIndexes}.
 */
public final class StoredPlans implements PlanSource, PlanTools.PlanIndexes {
    private static final TypeReference<List<Signal>> SIGNALS = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final TypeReference<List<Story>> STORIES = new TypeReference<>() {};
    private static final TypeReference<List<VerifierVerdict>> VERDICTS = new TypeReference<>() {};
    private static final TypeReference<List<SymbolId>> SYMBOLS = new TypeReference<>() {};
    private static final TypeReference<List<RepoPath>> PATHS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    private StoredPlans(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /** Plans in {@code skeptic.db}, migrated with the workflows schema. */
    public static StoredPlans sqlite(DataSource dataSource) {
        return new StoredPlans(dataSource);
    }

    @Override
    public Optional<Plan> plan(PrNumber pr, CommitSha head) {
        return analysed(pr, head).map(AnalysedPlan::plan);
    }

    @Override
    public Optional<PlanTools.PlanIndex> of(PrNumber pr, CommitSha head) {
        return jdbc.sql("SELECT base_index, head_index FROM analyse_plan WHERE pr = ? AND head_sha = ?")
                .param(pr.value())
                .param(head.hex())
                .query((rs, row) -> new PlanTools.PlanIndex(rs.getString(1), rs.getString(2)))
                .optional();
    }

    /** The plan of a head with how it was built, empty when that head was not analysed. */
    public Optional<AnalysedPlan> analysed(PrNumber pr, CommitSha head) {
        return jdbc.sql("SELECT * FROM analyse_plan WHERE pr = ? AND head_sha = ?")
                .param(pr.value())
                .param(head.hex())
                .query((rs, row) -> read(rs))
                .optional()
                .map(this::withUnits);
    }

    /** The PR's newest plan, whatever its head: an older head's while the new one is not analysed yet. */
    public Optional<AnalysedPlan> latest(PrNumber pr) {
        return jdbc.sql("""
                        SELECT * FROM analyse_plan WHERE pr = ?
                        ORDER BY analysed_at_nanos DESC, head_sha
                        LIMIT 1
                        """)
                .param(pr.value())
                .query((rs, row) -> read(rs))
                .optional()
                .map(this::withUnits);
    }

    /** Stores a plan in one transaction, replacing the head's earlier plan and all of its units. */
    public void save(AnalysedPlan analysed) {
        Plan plan = analysed.plan();
        tx.executeWithoutResult(status -> {
            jdbc.sql("DELETE FROM review_unit WHERE pr = ? AND head_sha = ?")
                    .param(plan.pr().value())
                    .param(plan.head().hex())
                    .update();
            jdbc.sql("DELETE FROM analyse_plan WHERE pr = ? AND head_sha = ?")
                    .param(plan.pr().value())
                    .param(plan.head().hex())
                    .update();
            jdbc.sql("""
                            INSERT INTO analyse_plan (pr, head_sha, merge_base, base_index, head_index, signals_json,
                                pending_json, stories_json, verdicts_json, job_id, analysed_at, analysed_at_nanos)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(plan.pr().value())
                    .param(plan.head().hex())
                    .param(analysed.mergeBase().hex())
                    .param(analysed.baseIndex().name())
                    .param(analysed.headIndex().name())
                    .param(AnalyseJson.write(plan.signals()))
                    .param(AnalyseJson.write(plan.pendingDecisions()))
                    .param(AnalyseJson.write(plan.stories()))
                    .param(AnalyseJson.write(plan.verdicts()))
                    .param(analysed.job().value())
                    .param(analysed.analysedAt().toString())
                    .param(nanos(analysed.analysedAt()))
                    .update();
            for (ReviewUnit unit : plan.units()) {
                jdbc.sql("""
                                INSERT INTO review_unit (pr, head_sha, id, position, risk, title, symbols_json,
                                    paths_json, signals_json, bundle_json, files_without_symbols)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """)
                        .param(plan.pr().value())
                        .param(plan.head().hex())
                        .param(unit.id())
                        .param(unit.position())
                        .param(unit.risk())
                        .param(unit.title())
                        .param(AnalyseJson.write(unit.symbols()))
                        .param(AnalyseJson.write(unit.paths()))
                        .param(AnalyseJson.write(unit.signals()))
                        .param(unit.bundleJson())
                        .param(analysed.filesWithoutSymbols().contains(unit.id()) ? 1 : 0)
                        .update();
            }
        });
    }

    private AnalysedPlan withUnits(AnalysedPlan withoutUnits) {
        Plan p = withoutUnits.plan();
        List<ReviewUnit> units = jdbc.sql("""
                        SELECT id, position, risk, title, symbols_json, paths_json, signals_json, bundle_json
                        FROM review_unit WHERE pr = ? AND head_sha = ? ORDER BY position
                        """)
                .param(p.pr().value())
                .param(p.head().hex())
                .query((rs, row) -> new ReviewUnit(
                        rs.getString("id"),
                        rs.getInt("position"),
                        rs.getDouble("risk"),
                        rs.getString("title"),
                        AnalyseJson.read(rs.getString("symbols_json"), SYMBOLS),
                        AnalyseJson.read(rs.getString("paths_json"), PATHS),
                        AnalyseJson.read(rs.getString("signals_json"), SIGNALS),
                        rs.getString("bundle_json")))
                .list();
        Plan plan = new Plan(p.pr(), p.head(), units, p.signals(), p.pendingDecisions(), p.stories(), p.verdicts());
        Set<String> withoutSymbols = Set.copyOf(jdbc.sql("""
                        SELECT id FROM review_unit WHERE pr = ? AND head_sha = ? AND files_without_symbols = 1
                        """)
                .param(p.pr().value())
                .param(p.head().hex())
                .query(String.class)
                .list());
        return new AnalysedPlan(
                plan,
                withoutUnits.mergeBase(),
                withoutUnits.baseIndex(),
                withoutUnits.headIndex(),
                withoutUnits.job(),
                withoutUnits.analysedAt(),
                withoutSymbols);
    }

    private static AnalysedPlan read(ResultSet rs) throws SQLException {
        Plan plan = new Plan(
                PrNumber.of(rs.getInt("pr")),
                CommitSha.of(rs.getString("head_sha")),
                List.of(),
                AnalyseJson.read(rs.getString("signals_json"), SIGNALS),
                AnalyseJson.read(rs.getString("pending_json"), STRINGS),
                AnalyseJson.read(rs.getString("stories_json"), STORIES),
                AnalyseJson.read(rs.getString("verdicts_json"), VERDICTS));
        return new AnalysedPlan(
                plan,
                CommitSha.of(rs.getString("merge_base")),
                IndexAvailability.valueOf(rs.getString("base_index")),
                IndexAvailability.valueOf(rs.getString("head_index")),
                JobId.of(rs.getString("job_id")),
                Instant.parse(rs.getString("analysed_at")));
    }

    private static long nanos(Instant at) {
        return Math.addExact(Math.multiplyExact(at.getEpochSecond(), 1_000_000_000L), at.getNano());
    }
}
