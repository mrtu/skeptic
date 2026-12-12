package dev.joao.skeptic.workflows.internal.explain;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CodeRefs;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.workflows.explain.Explanations;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The {@code explanation} table of {@code V021__explanation.sql}. */
public final class ExplanationRepository implements Explanations {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;

    public ExplanationRepository(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Stored request(Request r) {
        jdbc.sql("""
                        INSERT INTO explanation (id, pr, head_sha, merge_base, plan_job, model, effort, status,
                            requested_at, requested_at_nanos)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(r.id())
                .param(r.pr().value())
                .param(r.head().hex())
                .param(r.mergeBase().hex())
                .param(r.plan().value())
                .param(r.model())
                .param(r.effort())
                .param(REQUESTED)
                .param(r.at().toString())
                .param(nanos(r.at()))
                .update();
        return find(r.id()).orElseThrow();
    }

    @Override
    public void queued(String id, JobId job) {
        int bound = jdbc.sql("UPDATE explanation SET job_id = ? WHERE id = ? AND job_id IS NULL AND status = ?")
                .param(job.value())
                .param(id)
                .param(REQUESTED)
                .update();
        if (bound != 1) {
            throw new IllegalStateException("explanation " + id + " is not a request free to bind to job " + job);
        }
    }

    @Override
    public boolean withdraw(String id) {
        return jdbc.sql("DELETE FROM explanation WHERE id = ? AND status = ?")
                        .param(id)
                        .param(REQUESTED)
                        .update()
                > 0;
    }

    /**
     * Claims a request for its job, once: only a {@link #REQUESTED} one, and only by the job it was bound to when it
     * was queued ({@link #queued}). A request bound to no job, or to another, or claimed before (a replayed or resumed
     * job) is not claimed.
     *
     * @return true when this job claimed it
     */
    public boolean claim(String id, JobId job, Instant at) {
        return jdbc.sql("""
                                UPDATE explanation SET status = ?, job_id = ?, started_at = ?
                                WHERE id = ? AND status = ? AND job_id = ?
                                """)
                        .param(JobStatus.RUNNING.name())
                        .param(job.value())
                        .param(at.toString())
                        .param(id)
                        .param(REQUESTED)
                        .param(job.value())
                        .update()
                > 0;
    }

    /** What the run started with: the overlay commits it read, its budget and its run directory. */
    public void started(JobId job, List<ModuleCommit> overlay, BigDecimal budgetUsd, Path runDirectory) {
        ArrayNode modules = JSON.createArrayNode();
        for (ModuleCommit m : overlay) {
            ObjectNode node = modules.addObject().put("module", m.module());
            m.commit().ifPresent(c -> node.put("commit", c));
        }
        jdbc.sql("UPDATE explanation SET overlay_json = ?, budget_usd = ?, run_dir = ? WHERE job_id = ?")
                .param(JSON.writeValueAsString(modules))
                .param(budgetUsd.doubleValue())
                .param(runDirectory.toString())
                .param(job.value())
                .update();
    }

    public void recordSession(JobId job, String session) {
        jdbc.sql("UPDATE explanation SET session_id = ? WHERE job_id = ?")
                .param(session)
                .param(job.value())
                .update();
    }

    /** The call's cost and usage, as the runner reported them. */
    public void recordCall(JobId job, double costUsd, int tokensIn, int tokensOut, int turns) {
        jdbc.sql("UPDATE explanation SET cost_usd = ?, tokens_in = ?, tokens_out = ?, turns = ? WHERE job_id = ?")
                .param(costUsd)
                .param(tokensIn)
                .param(tokensOut)
                .param(turns)
                .param(job.value())
                .update();
    }

    /** Records how the run ended, once: a row that ended already keeps its ending. */
    public void finish(
            JobId job,
            JobStatus status,
            Optional<String> code,
            Optional<String> reason,
            Optional<Explanation> explanation,
            Instant at) {
        ArrayNode stories = JSON.createArrayNode();
        ArrayNode dropped = JSON.createArrayNode();
        ArrayNode refs = JSON.createArrayNode();
        explanation.ifPresent(e -> {
            for (Explanation.Story s : e.stories()) {
                ObjectNode story = stories.addObject().put("story", s.story()).put("flowSummary", s.flowSummary());
                ArrayNode notes = story.putArray("stageNotes");
                for (Explanation.StageNote n : s.stageNotes()) {
                    ObjectNode note =
                            notes.addObject().put("symbol", n.symbol()).put("note", n.note());
                    n.edge()
                            .ifPresent(edge -> note.putObject("edge")
                                    .put("callee", edge.callee())
                                    .put("path", edge.path())
                                    .put("line", edge.line())
                                    .put("confidence", edge.confidence()));
                }
            }
            e.droppedReasons().forEach(dropped::add);
            e.refs().forEach(c -> refs.addObject().put("n", c.n()).put("ref", CodeRefs.format(c.ref())));
        });
        jdbc.sql("""
                        UPDATE explanation SET status = ?, reason_code = ?, reason = ?, stories_json = ?, dropped = ?,
                            dropped_json = ?, refs_json = ?, refs_dropped = ?, finished_at = ?
                        WHERE job_id = ? AND status = 'RUNNING'
                        """)
                .param(status.name())
                .param(code.orElse(null))
                .param(reason.orElse(null))
                .param(JSON.writeValueAsString(stories))
                .param(explanation.map(Explanation::dropped).orElse(0))
                .param(JSON.writeValueAsString(dropped))
                .param(JSON.writeValueAsString(refs))
                .param(explanation.map(Explanation::refsDropped).orElse(0))
                .param(at.toString())
                .param(job.value())
                .update();
    }

    @Override
    public Optional<Stored> find(String id) {
        return jdbc.sql("SELECT * FROM explanation WHERE id = ?")
                .param(id)
                .query(ExplanationRepository::map)
                .optional();
    }

    @Override
    public Optional<Stored> ofJob(JobId job) {
        return jdbc.sql("SELECT * FROM explanation WHERE job_id = ?")
                .param(job.value())
                .query(ExplanationRepository::map)
                .optional();
    }

    @Override
    public Optional<Stored> latest(PrNumber pr) {
        return of(pr).stream().findFirst();
    }

    @Override
    public List<Stored> of(PrNumber pr) {
        return jdbc.sql("SELECT * FROM explanation WHERE pr = ? ORDER BY requested_at_nanos DESC, id DESC")
                .param(pr.value())
                .query(ExplanationRepository::map)
                .list();
    }

    private static Stored map(ResultSet rs, int row) throws SQLException {
        double budget = rs.getDouble("budget_usd");
        boolean noBudget = rs.wasNull();
        return new Stored(
                rs.getString("id"),
                PrNumber.of(rs.getInt("pr")),
                CommitSha.of(rs.getString("head_sha")),
                CommitSha.of(rs.getString("merge_base")),
                JobId.of(rs.getString("plan_job")),
                Optional.ofNullable(rs.getString("job_id")).map(JobId::of),
                overlay(rs.getString("overlay_json")),
                rs.getString("model"),
                rs.getString("effort"),
                noBudget ? Optional.empty() : Optional.of(BigDecimal.valueOf(budget)),
                rs.getString("status"),
                Optional.ofNullable(rs.getString("reason_code")),
                Optional.ofNullable(rs.getString("reason")),
                rs.getDouble("cost_usd"),
                rs.getInt("tokens_in"),
                rs.getInt("tokens_out"),
                rs.getInt("turns"),
                stories(rs.getString("stories_json")),
                rs.getInt("dropped"),
                strings(rs.getString("dropped_json")),
                Instant.parse(rs.getString("requested_at")),
                Optional.ofNullable(rs.getString("started_at")).map(Instant::parse),
                Optional.ofNullable(rs.getString("finished_at")).map(Instant::parse),
                refs(rs.getString("refs_json")),
                rs.getInt("refs_dropped"));
    }

    /** The citations read back. One that no longer parses, or repeats a number, is left out. */
    private static List<Explanation.Citation> refs(String json) {
        List<Explanation.Citation> out = new ArrayList<>();
        java.util.Set<Integer> numbers = new java.util.HashSet<>();
        for (JsonNode r : JSON.readTree(json)) {
            int n = r.path("n").asInt(0);
            Optional<CodeRef> ref = CodeRefs.parse(r.path("ref").asString(""));
            if (ref.isPresent()
                    && n >= 1
                    && n <= Explanation.MAX_REFS
                    && numbers.add(n)
                    && out.size() < Explanation.MAX_REFS) {
                out.add(new Explanation.Citation(n, ref.get()));
            }
        }
        return out;
    }

    /** A stage note's edge read back, empty when it has none or it is not one. */
    private static Optional<Explanation.StageEdge> edge(JsonNode node) {
        if (!node.isObject()
                || !node.path("callee").isString()
                || !node.path("path").isString()
                || !node.path("confidence").isString()
                || node.path("line").asInt(0) < 1) {
            return Optional.empty();
        }
        return Optional.of(new Explanation.StageEdge(
                node.path("callee").asString(),
                node.path("path").asString(),
                node.path("line").asInt(),
                node.path("confidence").asString()));
    }

    private static List<ModuleCommit> overlay(String json) {
        List<ModuleCommit> out = new ArrayList<>();
        for (JsonNode m : JSON.readTree(json)) {
            out.add(new ModuleCommit(
                    m.path("module").asString(),
                    m.path("commit").isString() ? Optional.of(m.path("commit").asString()) : Optional.empty()));
        }
        return out;
    }

    private static List<Explanation.Story> stories(String json) {
        List<Explanation.Story> out = new ArrayList<>();
        for (JsonNode s : JSON.readTree(json)) {
            List<Explanation.StageNote> notes = new ArrayList<>();
            for (JsonNode n : s.path("stageNotes")) {
                notes.add(new Explanation.StageNote(
                        n.path("symbol").asString(), n.path("note").asString(), edge(n.path("edge"))));
            }
            out.add(new Explanation.Story(
                    s.path("story").asString(), s.path("flowSummary").asString(), notes));
        }
        return out;
    }

    private static List<String> strings(String json) {
        List<String> out = new ArrayList<>();
        JSON.readTree(json).forEach(n -> out.add(n.asString()));
        return out;
    }

    private static long nanos(Instant at) {
        return Math.addExact(Math.multiplyExact(at.getEpochSecond(), 1_000_000_000L), at.getNano());
    }
}
