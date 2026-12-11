package dev.joao.skeptic.app.api.annotations;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.line;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.HintKind;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/prs/{n}/annotations} over the real wiring: the workspace repository in memory, {@code CodeFixture}'s
 * index at {@code head} and {@code base}, findings, hints and a plan stored as their jobs store them, threads from the
 * snapshot. Every response is validated against the contract.
 *
 * <p>Its own Spring context (the extra property): it syncs {@code head2}, which {@code CodeIntelApiTest}, sharing the
 * same beans otherwise, relies on no PR having pinned.
 */
@SpringBootTest(properties = {GateHandlerConfig.NO_GH, "skeptic.test.context=annotations"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, dev.joao.skeptic.app.api.code.CodeFixture.Beans.class})
class AnnotationsApiTest {

    static final String ANNOTATIONS = "/api/prs/{n}/annotations";
    static final Instant FIRST = Instant.parse("2026-12-01T10:00:00Z");
    static final Instant SECOND = Instant.parse("2026-12-02T10:00:00Z");
    static final SymbolId RUN = SymbolId.of("a.Service#run()");
    static final SymbolId HELPER = SymbolId.of("a.Service#helper()");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    SubmissionSink sink;

    @Autowired
    StoredPlans plans;

    @Autowired
    UlidGenerator ids;

    @Autowired
    DataSource dataSource;

    JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        jdbc = JdbcClient.create(dataSource);
    }

    /** A response, the query sent as already encoded, validated against the contract. */
    private Api.Response get(int pr, String query, Optional<String> ifNoneMatch) {
        var request = mvc.get()
                .uri(URI.create("/api/prs/" + pr + "/annotations" + query))
                .header("Host", "127.0.0.1:7779");
        if (ifNoneMatch.isPresent()) {
            request = request.header("If-None-Match", ifNoneMatch.get());
        }
        MockHttpServletResponse response = request.exchange().getResponse();
        String body;
        try {
            body = response.getContentAsString(StandardCharsets.UTF_8);
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
        OpenApiContract.get().assertValid("GET", ANNOTATIONS, response.getStatus(), response.getContentType(), body);
        lastEtag = Optional.ofNullable(response.getHeader("ETag"));
        return new Api.Response(response.getStatus(), response.getContentType(), body);
    }

    private Optional<String> lastEtag = Optional.empty();

    private JsonNode ok(int pr, String query) {
        Api.Response response = get(pr, query, Optional.empty());
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    /** The PR synced at {@code head}, with a finding with a flow, a hint and a plan there. */
    private void prepared(int pr) {
        snapshots.save(WorkspaceFixture.snapshot(pr, "head", FIRST));
        JobId review = JobId.of(ids.next());
        jdbc.sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'REVIEW', ?, ?, '{}', 'h', 'SUCCEEDED', 1, '2026-12-01T10:00:00Z')
                        """).params(review.value(), pr, sha("head").hex()).update();
        ReviewScope scope = new ReviewScope(review, PrNumber.of(pr), sha("tip"), sha("head"), Set.of());
        FindingFileId id = FindingFileId.parse(pr + "-W1").orElseThrow();
        SubmissionResult finding = sink.submitFinding(
                scope,
                new FindingSubmission(
                        id,
                        id.letter(),
                        "A finding " + WorkspaceFixture.HOSTILE,
                        Introduced.INTRODUCED,
                        List.of(new AnchorInput(
                                Side.HEAD,
                                RepoPath.of(SERVICE),
                                LineRange.line(5),
                                line("head", SERVICE, 5),
                                AnchorRole.PRIMARY)),
                        List.of(
                                new FlowStep(Optional.of(RUN), Optional.empty(), OptionalInt.empty(), "enters", false),
                                new FlowStep(
                                        Optional.empty(),
                                        Optional.of(RepoPath.of(SERVICE)),
                                        OptionalInt.of(21),
                                        "adds",
                                        false))));
        assertThat(finding).isInstanceOf(SubmissionResult.Accepted.class);
        SubmissionResult hint = sink.submitHint(
                scope,
                new HintSubmission(
                        HintKind.RISK,
                        Optional.of(new AnchorInput(
                                Side.HEAD,
                                RepoPath.of(SERVICE),
                                LineRange.of(21, 22),
                                line("head", SERVICE, 21) + "\n" + line("head", SERVICE, 22),
                                AnchorRole.PRIMARY)),
                        Optional.empty(),
                        "Check the added lines"));
        assertThat(hint).isInstanceOf(SubmissionResult.Accepted.class);
        plan(pr, "head");
    }

    private void plan(int pr, String head) {
        StoryNode root = new StoryNode(
                0,
                OptionalInt.empty(),
                StoryNode.Kind.CROSS_CUTTING,
                Optional.of(RUN),
                "run",
                true,
                List.of("body"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                List.of(),
                OptionalInt.empty(),
                false);
        StoryNode call = new StoryNode(
                1,
                OptionalInt.of(0),
                StoryNode.Kind.CALL,
                Optional.of(HELPER),
                "helper",
                false,
                List.of(),
                Optional.empty(),
                Optional.of(EdgeProvenance.RESOLVED),
                Optional.empty(),
                List.of(),
                OptionalInt.empty(),
                false);
        Story story = new Story(
                "S1",
                1,
                Story.Kind.CROSS_CUTTING,
                "Running",
                Optional.empty(),
                Optional.empty(),
                StorySource.INDEX,
                List.of(RUN, HELPER),
                List.of(),
                1.0,
                List.of(root, call),
                List.of(RepoPath.of(SERVICE)),
                true,
                List.of());
        Plan plan = new Plan(
                PrNumber.of(pr),
                sha(head),
                List.of(),
                List.of(new Signal(
                        "broad-catch",
                        Optional.of(RUN),
                        Optional.of(RepoPath.of(SERVICE)),
                        OptionalInt.of(5),
                        "Catches everything",
                        1)),
                List.of(),
                List.of(story),
                List.of());
        plans.save(new AnalysedPlan(
                plan,
                sha("base"),
                IndexAvailability.READY,
                IndexAvailability.READY,
                JobId.of(ids.next()),
                FIRST,
                Set.of()));
    }

    private static JsonNode byId(JsonNode page, String prefix) {
        for (JsonNode item : page.get("items")) {
            if (item.get("id").asString().startsWith(prefix)) {
                return item;
            }
        }
        throw new AssertionError("no " + prefix + " in " + page);
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(i -> ids.add(i.get("id").asString()));
        return ids;
    }

    private static JsonNode source(JsonNode page, String name) {
        for (JsonNode s : page.get("sources")) {
            if (s.get("source").asString().equals(name)) {
                return s;
            }
        }
        throw new AssertionError("no source " + name);
    }

    @Test
    void everyStoreIsServedResolvedAtTheHead() {
        int pr = 9101;
        prepared(pr);

        JsonNode page = ok(pr, "");

        assertThat(page.get("pr").asInt()).isEqualTo(pr);
        assertThat(page.get("head").asString()).isEqualTo(sha("head").hex());
        assertThat(page.get("mergeBase").asString()).isEqualTo(sha("base").hex());
        assertThat(ids(page))
                .anyMatch(i -> i.startsWith("finding:"))
                .anyMatch(i -> i.startsWith("flow-step:"))
                .anyMatch(i -> i.startsWith("hint:"))
                .contains(
                        "github-thread:thread-1",
                        "signal:pr:1",
                        "story-node:S1:0",
                        "story-node:S1:1",
                        "impacted-point:S1:0");
        JsonNode finding = byId(page, "finding:");
        JsonNode target = finding.get("targets").get(0);
        assertThat(target.get("ref").get("text").asString())
                .isEqualTo("skeptic:" + sha("head").hex() + ":h:src/main/java/a/Service.java:L5");
        assertThat(target.get("resolved").get("state").asString()).isEqualTo("CURRENT");
        assertThat(target.get("resolved").get("inDiff").asBoolean()).isTrue();
        assertThat(finding.get("title").asString())
                .as("untrusted text as given")
                .contains(WorkspaceFixture.HOSTILE);

        JsonNode run = byId(page, "flow-step:").get("targets").get(0).get("resolved");
        assertThat(run.get("at").get("lines").get("start").asInt())
                .as("run()'s declaration")
                .isEqualTo(3);
        JsonNode edge = byId(page, "story-node:S1:1").get("targets").get(0);
        assertThat(edge.get("ref").get("callee").asString()).isEqualTo(HELPER.value());
        assertThat(edge.get("resolved").get("at").get("lines").get("start").asInt())
                .as("the call site the index has")
                .isEqualTo(5);
        assertThat(byId(page, "github-thread:thread-1").get("title").asString()).isEqualTo(WorkspaceFixture.HOSTILE);

        assertThat(source(page, "findings").get("state").asString()).isEqualTo("OK");
        assertThat(source(page, "overlay").get("state").asString())
                .as("no overlay configured")
                .isEqualTo("OFF");
        assertThat(source(page, "overlay").get("detail").asString()).isNotBlank();
        assertThat(source(page, "graph-notes").get("state").asString()).isEqualTo("NOT_RUN");
        assertThat(source(page, "explanation").get("state").asString()).isEqualTo("NOT_RUN");
        assertThat(page.get("cut").size()).isZero();
    }

    @Test
    void aNewerHeadCarriesTheRefsAndStaysOnTheOlderPlan() {
        int pr = 9102;
        prepared(pr);
        snapshots.save(WorkspaceFixture.snapshot(pr, "head2", SECOND));

        JsonNode page = ok(pr, "");

        assertThat(page.get("head").asString()).isEqualTo(sha("head2").hex());
        JsonNode finding = byId(page, "finding:");
        assertThat(finding.get("targets").get(0).get("resolved").get("state").asString())
                .isEqualTo("UNCHANGED");
        assertThat(finding.get("provenance").get("outOfDate").asString()).isEqualTo("HEAD_CHANGED");
        JsonNode signal = byId(page, "signal:pr:1");
        assertThat(signal.get("provenance").get("commit").asString())
                .isEqualTo(sha("head").hex());
        assertThat(signal.get("targets").get(0).get("resolved").get("state").asString())
                .as("head2 is not indexed")
                .isEqualTo("UNRESOLVED");
        assertThat(ok(pr, "?head=" + sha("head").hex()).get("head").asString())
                .isEqualTo(sha("head").hex());
    }

    @Test
    void theEtagAnswers304UntilAStoreChanges() {
        int pr = 9103;
        prepared(pr);
        ok(pr, "");
        String etag = lastEtag.orElseThrow();

        Api.Response same = get(pr, "", Optional.of(etag));
        assertThat(same.status()).isEqualTo(304);
        assertThat(same.body()).isEmpty();
        assertThat(lastEtag).contains(etag);
        assertThat(get(pr, "", Optional.of("W/" + etag + ", \"other\"")).status())
                .isEqualTo(304);
        assertThat(get(pr, "?kinds=finding", Optional.of(etag)).status())
                .as("another filter")
                .isEqualTo(200);

        WorkspaceFixture.submit(sink, JobId.of(ids.next()), pr, "head", "W2", SERVICE, Side.HEAD, 22);
        Api.Response changed = get(pr, "", Optional.of(etag));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(lastEtag).isPresent().isNotEqualTo(Optional.of(etag));
        assertThat(ids(changed.json()).stream().filter(i -> i.startsWith("finding:")))
                .hasSize(2);
    }

    @Test
    void theFiltersAreHonoured() {
        int pr = 9104;
        prepared(pr);

        JsonNode findings = ok(pr, "?kinds=finding,flow-step");
        assertThat(ids(findings)).allMatch(i -> i.startsWith("finding:") || i.startsWith("flow-step:"));
        assertThat(findings.get("sources")).hasSize(1);
        assertThat(ids(ok(pr, "?sources=GITHUB"))).containsExactly("github-thread:thread-1");
        JsonNode onService = ok(pr, "?paths=" + SERVICE);
        assertThat(ids(onService))
                .as("symbol refs count in their declaration's file")
                .contains("signal:pr:1", "story-node:S1:0")
                .anyMatch(i -> i.startsWith("flow-step:"));
        assertThat(ids(ok(pr, "?paths=docs/none.txt"))).isEmpty();
        assertThat(ids(ok(pr, "?paths=docs/none.txt&paths=" + SERVICE))).isEqualTo(ids(onService));
    }

    @Test
    void badFiltersAreBadRequestsAndAnUnknownPrOrHeadIsNotFound() {
        int pr = 9105;
        prepared(pr);

        assertThat(get(pr, "?kinds=finding,nope", Optional.empty()).status()).isEqualTo(400);
        assertThat(get(pr, "?sources=SOMEONE", Optional.empty()).status()).isEqualTo(400);
        assertThat(get(pr, "?paths=../etc/passwd", Optional.empty()).status()).isEqualTo(400);
        String many = String.join(
                "&",
                IntStream.rangeClosed(1, 51)
                        .mapToObj(i -> "paths=f" + i + ".txt")
                        .toList());
        assertThat(get(pr, "?" + many, Optional.empty()).status()).isEqualTo(400);
        assertThat(get(9199, "", Optional.empty()).status()).isEqualTo(404);
        assertThat(get(pr, "?head=" + sha("other").hex(), Optional.empty()).status())
                .isEqualTo(404);
    }

    @Test
    void theAnnotationsAgreeWithTheKindEndpoints() {
        int pr = 9106;
        prepared(pr);
        JsonNode page = ok(pr, "");

        Api api = new Api(mvc);
        JsonNode findings =
                api.get("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings").json();
        assertThat(findings).isNotEmpty();
        for (JsonNode f : findings) {
            JsonNode a = byId(page, "finding:" + f.get("key").asString());
            List<String> anchors = new ArrayList<>();
            f.get("anchors")
                    .forEach(x -> anchors.add(
                            x.get("commit").asString() + ":" + x.get("path").asString() + ":"
                                    + x.get("lines").get("start").asInt() + "-"
                                    + x.get("lines").get("end").asInt()));
            List<String> targets = new ArrayList<>();
            a.get("targets")
                    .forEach(t -> targets.add(t.get("ref").get("commit").asString() + ":"
                            + t.get("ref").get("path").asString() + ":"
                            + t.get("ref").get("lines").get("start").asInt()
                            + "-" + t.get("ref").get("lines").get("end").asInt()));
            assertThat(targets).containsExactlyInAnyOrderElementsOf(anchors);
            assertThat(a.get("title").asString()).isEqualTo(f.get("title").asString());
        }
        JsonNode threads =
                api.get("/api/prs/{n}/threads", "/api/prs/" + pr + "/threads").json();
        assertThat(threads).isNotEmpty();
        for (JsonNode t : threads) {
            JsonNode ref = byId(page, "github-thread:" + t.get("id").asString())
                    .get("targets")
                    .get(0)
                    .get("ref");
            assertThat(ref.get("path").asString()).isEqualTo(t.get("path").asString());
            assertThat(ref.get("lines").get("start").asInt())
                    .isEqualTo(t.get("line").asInt());
        }
    }

    @Test
    void readingThePageWritesNothing() {
        int pr = 9107;
        prepared(pr);
        String before = counts();

        ok(pr, "");
        ok(pr, "?head=" + sha("head").hex() + "&paths=" + SERVICE);

        assertThat(counts()).isEqualTo(before);
    }

    private String counts() {
        return jdbc.sql("""
                        SELECT (SELECT COUNT(*) FROM finding) || ':' || (SELECT COUNT(*) FROM finding_anchor) || ':'
                            || (SELECT COUNT(*) FROM finding_flow) || ':' || (SELECT COUNT(*) FROM hint) || ':'
                            || (SELECT COUNT(*) FROM analyse_plan) || ':' || (SELECT COUNT(*) FROM pr_head) || ':'
                            || (SELECT COUNT(*) FROM pending_edit) || ':'
                            || COALESCE((SELECT seq FROM sqlite_sequence WHERE name = 'finding_change'), 0)
                        """).query(String.class).single();
    }
}
