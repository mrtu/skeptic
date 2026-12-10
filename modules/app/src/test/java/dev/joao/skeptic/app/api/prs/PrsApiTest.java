package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandler;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/prs}, {@code /api/prs/{n}} and {@code /api/prs/{n}/reviews} over the SQLite snapshot store, validated
 * against the contract. PR and review file text is untrusted: it must come back as JSON strings, byte for byte, never
 * as markup. Rebase verdicts come from an in-memory store, which takes the place of UX-1's.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({GateHandlerConfig.class, PrsApiTest.Verdicts.class})
class PrsApiTest {

    /** Rebase verdicts in memory, the bean the review status reads (UX-1 stores the real ones). */
    @TestConfiguration(proxyBeanMethods = false)
    static class Verdicts {
        @Bean
        @Primary
        InMemoryRebaseVerdicts testRebaseVerdicts() {
            return new InMemoryRebaseVerdicts();
        }

        @Bean
        @Primary
        Findings testFindings() {
            return new Findings();
        }

        /** The counts of {@link Findings}, grouped as the store's one query groups them. */
        @Bean
        @Primary
        dev.joao.skeptic.findings.FindingCounts testFindingCounts(Findings findings) {
            return statuses -> {
                Map<PrNumber, Map<Severity, Integer>> counts = new java.util.HashMap<>();
                findings.byPr.forEach((pr, list) -> list.stream()
                        .filter(f -> statuses.contains(f.status()))
                        .forEach(f -> counts.computeIfAbsent(pr, p -> new java.util.EnumMap<>(Severity.class))
                                .merge(f.severity(), 1, Integer::sum)));
                return counts;
            };
        }
    }

    /** Findings per PR as a test sets them, the store {@code findingCounts} reads. */
    static final class Findings implements FindingQuery {
        final Map<PrNumber, List<FindingView>> byPr = new ConcurrentHashMap<>();

        @Override
        public List<FindingView> findings(PrNumber pr) {
            return byPr.getOrDefault(pr, List.of());
        }

        @Override
        public Optional<FindingView> finding(FindingKey key) {
            return Optional.empty();
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            return List.of();
        }

        @Override
        public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
            return Map.of();
        }

        @Override
        public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
            return Map.of();
        }
    }

    private static final String HOSTILE = "<script>alert('x')</script> & \"quotes\" \u2028";

    /** Hostile text as a verdict, on one line as a review file holds it. */
    private static final String VERDICT = "<script>alert('x')</script> & \"quotes\" Hold";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    JobQueue queue;

    @Autowired
    GateHandler gates;

    @Autowired
    InMemoryRebaseVerdicts verdicts;

    @Autowired
    SkepticProperties skeptic;

    @Autowired
    Findings findings;

    Api api;

    /** Review files a test wrote into the shared reviews directory, removed after it. */
    final List<Path> written = new ArrayList<>();

    @AfterEach
    void removeReviewFiles() throws IOException {
        for (Path file : written) {
            Files.deleteIfExists(file);
        }
    }

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @AfterEach
    void openGates() {
        gates.openAll();
        await(
                "the queue to be idle",
                () -> queue.list(JobFilter.all()).stream()
                        .allMatch(j -> j.status().isTerminal()));
        gates.closeNewGates();
    }

    @Test
    void listsSnapshottedPrsNewestActivityFirstWithTheLatestJobStatus() {
        snapshots.save(snapshot(3001, sha('1'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        snapshots.save(snapshot(3002, sha('2'), Instant.parse("2026-12-02T10:00:00Z"), "MERGED"));
        snapshots.save(snapshot(3001, sha('3'), Instant.parse("2026-12-03T10:00:00Z"), "OPEN"));

        JsonNode list = api.get("/api/prs", "/api/prs").json();
        List<Integer> numbers = numbers(list);
        assertThat(numbers.indexOf(3001)).isLessThan(numbers.indexOf(3002));
        JsonNode pr3001 = find(list, 3001);
        assertThat(pr3001.get("head").asString()).as("the latest head").isEqualTo(sha('3').hex());
        assertThat(pr3001.get("reviewState").asString()).isEqualTo("none");
        assertThat(pr3001.get("review").get("freshness").asString())
                .as("no review file")
                .isEqualTo("none");
        assertThat(pr3001.get("review").get("next").asString()).isEqualTo("REVIEW");
        assertThat(pr3001.get("review").get("runs").asInt()).isZero();
        assertThat(pr3001.has("reviewedHead")).isFalse();
        assertThat(pr3001.get("updatedAt").asString()).isEqualTo("2026-12-03T10:00:00Z");
        assertThat(find(list, 3002).get("state").asString()).isEqualTo("MERGED");

        // A running job for the PR shows, and its activity moves the PR to the top
        api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":3002}");
        await("the job to run", () -> gates.started(3002));
        JsonNode running = api.get("/api/prs", "/api/prs?filter=all").json();
        assertThat(find(running, 3002).get("reviewState").asString()).isEqualTo("running");
        assertThat(numbers(running).indexOf(3002)).isLessThan(numbers(running).indexOf(3001));

        gates.open(3002);
        await(
                "the job to finish",
                () -> queue.list(JobFilter.forPr(3002)).stream()
                        .allMatch(j -> j.status().isTerminal()));
        assertThat(find(api.get("/api/prs", "/api/prs").json(), 3002)
                        .get("reviewState")
                        .asString())
                .isEqualTo("none");
    }

    @Test
    void detailCarriesTheLatestSnapshotAndEveryHead() {
        snapshots.save(snapshot(3101, sha('4'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        snapshots.save(snapshot(3101, sha('5'), Instant.parse("2026-12-02T10:00:00Z"), "open"));

        JsonNode detail = api.get("/api/prs/{n}", "/api/prs/3101").json();
        assertThat(detail.get("number").asInt()).isEqualTo(3101);
        assertThat(detail.get("state").asString()).isEqualTo("OPEN");
        assertThat(detail.get("head").asString()).isEqualTo(sha('5').hex());
        assertThat(detail.get("baseRef").asString()).isEqualTo("master");
        assertThat(detail.get("mergeBase").asString()).isEqualTo(sha('a').hex());
        assertThat(detail.get("baseTip").asString()).isEqualTo(sha('b').hex());
        assertThat(detail.get("stackParents").get(0).asInt()).isEqualTo(3000);
        assertThat(detail.get("linearIds").get(0).asString()).isEqualTo("ENG-1");
        List<String> heads = StreamSupport.stream(detail.get("heads").spliterator(), false)
                .map(h -> h.get("head").asString())
                .toList();
        assertThat(heads).containsExactly(sha('5').hex(), sha('4').hex());
    }

    @Test
    void untrustedPrTextIsReturnedAsJsonStrings() {
        snapshots.save(snapshot(3201, sha('6'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));

        Api.Response response = api.get("/api/prs/{n}", "/api/prs/3201");
        assertThat(response.contentType()).startsWith("application/json");
        JsonNode detail = response.json();
        assertThat(detail.get("title").asString()).isEqualTo(HOSTILE);
        assertThat(detail.get("body").asString()).isEqualTo("body " + HOSTILE);
        assertThat(detail.get("author").asString()).isEqualTo("author " + HOSTILE);

        Api.Response list = api.get("/api/prs", "/api/prs");
        assertThat(list.contentType()).startsWith("application/json");
        assertThat(find(list.json(), 3201).get("title").asString()).isEqualTo(HOSTILE);
    }

    @Test
    void unknownOrBadPrNumbersAreNotFoundProblems() {
        for (String n : List.of("999999", "0", "-1", "abc")) {
            Api.Response response = api.get("/api/prs/{n}", "/api/prs/" + n);
            assertThat(response.status()).as(n).isEqualTo(404);
            assertThat(response.contentType()).as(n).startsWith("application/problem+json");
        }
        Api.Response badFilter = api.get("/api/prs", "/api/prs?filter=mine");
        assertThat(badFilter.status()).isEqualTo(400);
    }

    @Test
    void theReviewStatusFollowsTheReviewFileAndTheRebaseVerdictForItsHead() throws IOException {
        snapshots.save(snapshot(3301, sha('7'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        review(3301, "NO-ISSUE", sha('6'), "Request changes");
        verdicts.record(new RebaseRecord(
                PrNumber.of(3301),
                sha('6'),
                sha('7'),
                RebaseResult.REBASE_ONLY,
                Instant.parse("2026-12-02T10:00:00Z")));

        JsonNode listed = find(api.get("/api/prs", "/api/prs").json(), 3301);
        JsonNode detail = api.get("/api/prs/{n}", "/api/prs/3301").json();
        for (JsonNode pr : List.of(listed, detail)) {
            JsonNode review = pr.get("review");
            assertThat(pr.get("reviewedHead").asString()).isEqualTo(sha('6').hex());
            assertThat(review.get("freshness").asString()).isEqualTo("rebased");
            assertThat(review.get("next").asString()).isEqualTo("CARRY_FORWARD");
            assertThat(review.get("running").asBoolean()).isFalse();
            assertThat(review.get("reviewedHead").asString()).isEqualTo(sha('6').hex());
            assertThat(review.get("verdict").get("kind").asString()).isEqualTo("REQUEST_CHANGES");
            assertThat(review.get("verdict").get("text").asString()).isEqualTo("Request changes");
            assertThat(review.get("rebase").get("result").asString()).isEqualTo("REBASE_ONLY");
            assertThat(review.get("rebase").get("from").asString()).isEqualTo(sha('6').hex());
            assertThat(review.get("rebase").get("to").asString()).isEqualTo(sha('7').hex());
            assertThat(review.get("rebase").get("recordedAt").asString()).isEqualTo("2026-12-02T10:00:00Z");
            assertThat(review.get("runs").asInt()).isEqualTo(1);
            assertThat(review.get("lastRun").get("source").asString()).isEqualTo("FILE_LOG");
            assertThat(review.get("lastRun").get("kind").asString()).isEqualTo("INITIAL");
        }

        // a substantive change recorded later for the same pair makes it stale
        verdicts.record(new RebaseRecord(
                PrNumber.of(3301),
                sha('6'),
                sha('7'),
                RebaseResult.SUBSTANTIVE,
                Instant.parse("2026-12-03T10:00:00Z")));
        JsonNode stale = api.get("/api/prs/{n}", "/api/prs/3301").json().get("review");
        assertThat(stale.get("freshness").asString()).isEqualTo("stale");
        assertThat(stale.get("next").asString()).isEqualTo("RE_REVIEW");
    }

    @Test
    void theHistoryListsTheReviewLogAndUntrustedTextAsJsonStrings() throws IOException {
        snapshots.save(snapshot(3311, sha('8'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        review(3311, "NO-ISSUE", sha('8'), VERDICT);

        Api.Response response = api.get("/api/prs/{n}/reviews", "/api/prs/3311/reviews");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.contentType()).startsWith("application/json");
        JsonNode rows = response.json();
        assertThat(rows.size()).isEqualTo(1);
        JsonNode run = rows.get(0);
        assertThat(run.get("kind").asString()).isEqualTo("INITIAL");
        assertThat(run.get("source").asString()).isEqualTo("FILE_LOG");
        assertThat(run.get("date").asString()).isEqualTo("2026-12-01");
        assertThat(run.get("head").asString()).isEqualTo(sha('8').hex().substring(0, 10));
        assertThat(run.get("verdict").get("text").asString()).isEqualTo(VERDICT);
        assertThat(run.get("verdict").get("kind").asString()).isEqualTo("OTHER");
        assertThat(run.get("findings").get("WARNING").asInt()).isEqualTo(1);

        JsonNode status = api.get("/api/prs/{n}", "/api/prs/3311").json().get("review");
        assertThat(status.get("freshness").asString()).isEqualTo("current");
        assertThat(status.get("next").asString()).isEqualTo("NONE");
        assertThat(status.get("verdict").get("text").asString()).isEqualTo(VERDICT);
    }

    @Test
    void theHistoryOfAPrNeverSyncedIsNotFoundAndOfOneWithSeveralReviewFilesAConflict() throws IOException {
        for (String n : List.of("999999", "0", "-1", "abc", "3321")) {
            Api.Response response = api.get("/api/prs/{n}/reviews", "/api/prs/" + n + "/reviews");
            assertThat(response.status()).as(n).isEqualTo(404);
            assertThat(response.contentType()).as(n).startsWith("application/problem+json");
        }
        snapshots.save(snapshot(3321, sha('9'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        JsonNode empty =
                api.get("/api/prs/{n}/reviews", "/api/prs/3321/reviews").json();
        assertThat(empty.isArray()).isTrue();
        assertThat(empty.size()).as("no review file and no jobs").isZero();

        review(3321, "NO-ISSUE", sha('9'), "Approve");
        review(3321, "ENG-1", sha('9'), "Approve");
        Api.Response conflict = api.get("/api/prs/{n}/reviews", "/api/prs/3321/reviews");
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.contentType()).startsWith("application/problem+json");

        // the queue still lists the PR, whose review's head is then unknown
        JsonNode listed = find(api.get("/api/prs", "/api/prs").json(), 3321);
        assertThat(listed.get("review").get("freshness").asString()).isEqualTo("unknown");
        assertThat(api.get("/api/prs/{n}", "/api/prs/3321").status()).isEqualTo(200);
    }

    /** Writes a review file of {@code pr} reviewed at {@code head}, with one finding and an initial review entry. */
    private void review(int pr, String issue, CommitSha head, String verdict) throws IOException {
        String text = String.join(
                "\n",
                "# PR #" + pr + " Review - Status",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#" + pr + "](https://github.com/example/repo/pull/" + pr + ") |",
                "| Reviewed at head | `" + head.hex() + "` |",
                "| Review performed | 2026-12-01 |",
                "| Skill version | 2026-09-09 |",
                "| Verdict | " + verdict + " |",
                "",
                "## Summary",
                "",
                "Fine.",
                "",
                "## Findings",
                "",
                "#### Warnings (should fix)",
                "",
                "##### " + pr + "-W1 - A warning",
                "- **Where:** `src/A.java:3`",
                "- **Raised:** 2026-12-01 · **Status:** Open",
                "- **What:** Something.",
                "- **Failure:** It breaks.",
                "- **Rule:** Rule",
                "",
                "## Review log",
                "",
                "### 2026-12-01 - initial review @ `" + head.hex().substring(0, 10) + "` (skill 2026-09-09) - "
                        + verdict,
                "",
                "First pass.",
                "",
                "| ID | Disposition | Rationale |",
                "|---|---|---|",
                "| " + pr + "-W1 | Open | Raised |",
                "",
                "## Verdict",
                "",
                "**Approve.**",
                "");
        Path dir = skeptic.reviewsDir();
        Files.createDirectories(dir);
        Path file = dir.resolve(issue + "_pr_" + pr + "_review.md");
        Files.writeString(file, text);
        written.add(file);
    }

    @Test
    void findingCountsAreTheOpenAndRegressedFindingsPerSeverity() {
        snapshots.save(snapshot(3401, sha('9'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        snapshots.save(snapshot(3402, sha('9'), Instant.parse("2026-12-01T10:00:00Z"), "OPEN"));
        PrNumber pr = PrNumber.of(3401);
        findings.byPr.put(
                pr,
                List.of(
                        finding(pr, 1, Severity.BLOCKER, FindingStatus.OPEN),
                        finding(pr, 2, Severity.WARNING, FindingStatus.OPEN),
                        finding(pr, 3, Severity.WARNING, FindingStatus.REGRESSED),
                        finding(pr, 4, Severity.WARNING, FindingStatus.VOIDED),
                        finding(pr, 5, Severity.SUGGESTION, FindingStatus.OPEN),
                        finding(pr, 6, Severity.NIT, FindingStatus.FIXED),
                        finding(pr, 7, Severity.NIT, FindingStatus.DRAFT),
                        finding(pr, 8, Severity.BLOCKER, FindingStatus.NOT_RELEVANT)));

        // Validated against the contract: an object of integers by severity, in the list and the detail
        JsonNode listed = find(api.get("/api/prs", "/api/prs").json(), 3401);
        JsonNode detail = api.get("/api/prs/{n}", "/api/prs/3401").json();
        for (JsonNode node : List.of(listed, detail)) {
            JsonNode counts = node.get("findingCounts");
            assertThat(counts.isObject()).isTrue();
            assertThat(counts.propertyNames()).containsExactlyInAnyOrder("BLOCKER", "WARNING", "SUGGESTION");
            assertThat(counts.get("BLOCKER").asInt()).isEqualTo(1);
            assertThat(counts.get("WARNING").asInt()).as("open and regressed").isEqualTo(2);
            assertThat(counts.get("SUGGESTION").asInt()).isEqualTo(1);
        }
        // A PR with no open findings sends an empty object, not nothing
        JsonNode clean = find(api.get("/api/prs", "/api/prs").json(), 3402).get("findingCounts");
        assertThat(clean.isObject()).isTrue();
        assertThat(clean.size()).isZero();
    }

    private static FindingView finding(PrNumber pr, int n, Severity severity, FindingStatus status) {
        return new FindingView(
                FindingKey.of("01J000000000000000000000" + (10 + n)),
                pr,
                Optional.empty(),
                severity,
                "Finding " + n,
                Optional.empty(),
                FindingOrigin.SUBMISSION,
                status,
                List.of(),
                List.of());
    }

    @Test
    void stateFallsBackToOpenForAnythingGhDoesNotReport() {
        assertThat(PrsController.state("")).isEqualTo("OPEN");
        assertThat(PrsController.state("closed")).isEqualTo("CLOSED");
        assertThat(PrsController.reviewState(Optional.empty())).isEqualTo("none");
    }

    private static PrSnapshot snapshot(int n, CommitSha head, Instant syncedAt, String state) {
        PrNumber pr = PrNumber.of(n);
        String title = n == 3201 ? HOSTILE : "PR " + n;
        String author = n == 3201 ? "author " + HOSTILE : "someone";
        PrContext context = new PrContext(
                pr,
                title,
                author,
                "body " + HOSTILE,
                state,
                "master",
                sha('a'),
                List.of(PrNumber.of(3000)),
                List.of("ENG-1"),
                List.of(new CiCheck("build", "failure", List.of("unit"), List.of("boom"))),
                List.of(new ReviewThread(
                        "thread-1",
                        Optional.of(RepoPath.of("src/A.java")),
                        Optional.of(3),
                        false,
                        List.of(new ThreadComment("reviewer", HOSTILE, syncedAt)))));
        return new PrSnapshot(
                pr,
                title,
                author,
                "https://github.com/netspringio/netspring/pull/" + n,
                "master",
                head,
                sha('a'),
                sha('b'),
                syncedAt,
                context);
    }

    private static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    private static List<Integer> numbers(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false)
                .map(p -> p.get("number").asInt())
                .toList();
    }

    private static JsonNode find(JsonNode list, int number) {
        return StreamSupport.stream(list.spliterator(), false)
                .filter(p -> p.get("number").asInt() == number)
                .findFirst()
                .orElseThrow(() -> new AssertionError("PR " + number + " not listed"));
    }
}
