package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandler;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/prs} and {@code /api/prs/{n}} over the SQLite snapshot store, validated against the contract. PR text
 * is untrusted: it must come back as JSON strings, byte for byte, never as markup.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class PrsApiTest {

    private static final String HOSTILE = "<script>alert('x')</script> & \"quotes\" \u2028";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    JobQueue queue;

    @Autowired
    GateHandler gates;

    Api api;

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
