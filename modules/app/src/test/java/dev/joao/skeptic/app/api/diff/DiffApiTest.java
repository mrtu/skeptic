package dev.joao.skeptic.app.api.diff;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.ADDED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GENERATED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GONE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.OLD;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.RENAMED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryGit;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code /files}, {@code /diff} and {@code /viewed} over a repository in memory, every response checked against the
 * contract. Each test uses its own PR, since the context and its database are shared.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, DiffApiTest.Flaky.class})
class DiffApiTest {

    /** How many fingerprints git fails to give next, as under load: each answers {@code head:missing}. */
    private static final AtomicInteger GIT_FAILURES = new AtomicInteger();

    /** The app's fingerprints, failing while {@link #GIT_FAILURES} says so. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Flaky {
        @Bean
        @Primary
        Fingerprints flakyFingerprints(InMemoryGit git) {
            return new Fingerprints(git) {
                @Override
                public String of(PrDiff diff, FileDiff file) {
                    if (GIT_FAILURES.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                        return "head:" + Fingerprints.MISSING;
                    }
                    return super.of(diff, file);
                }
            };
        }
    }

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    SubmissionSink sink;

    @Autowired
    UlidGenerator ids;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @Test
    void filesListEveryChangeWithCountsAndRenames() {
        snapshots.save(snapshot(7401, "head", SYNCED));

        Map<String, JsonNode> files =
                byPath(api.get("/api/prs/{n}/files", "/api/prs/7401/files").json());
        assertThat(files.keySet()).containsExactlyInAnyOrder(ADDED, GONE, RENAMED, SERVICE, GENERATED);
        assertThat(files.get(ADDED).get("change").asString()).isEqualTo("ADDED");
        assertThat(files.get(ADDED).get("additions").asInt()).isEqualTo(3);
        assertThat(files.get(GONE).get("change").asString()).isEqualTo("DELETED");
        assertThat(files.get(GONE).get("deletions").asInt()).isEqualTo(5);
        assertThat(files.get(RENAMED).get("change").asString()).isEqualTo("RENAMED");
        assertThat(files.get(RENAMED).get("basePath").asString()).isEqualTo(OLD);
        assertThat(files.get(RENAMED).has("similarity")).isTrue();
        assertThat(files.get(SERVICE).get("additions").asInt()).isEqualTo(3);
        assertThat(files.get(SERVICE).get("deletions").asInt()).isEqualTo(1);
        assertThat(files.get(SERVICE).has("basePath"))
                .as("only renames carry a base path")
                .isFalse();
        assertThat(files.values()).allMatch(f -> !f.get("viewed").asBoolean());
        assertThat(files.get(SERVICE).has("findingCount")).isFalse();
    }

    @Test
    void filesCountTheFindingsAnchoredInThem() {
        snapshots.save(snapshot(7402, "head", SYNCED));
        JobId job = JobId.of(ids.next());
        WorkspaceFixture.submit(sink, job, 7402, "head", "W1", SERVICE, Side.HEAD, 5);
        WorkspaceFixture.submit(sink, job, 7402, "head", "S1", SERVICE, Side.HEAD, 21);
        WorkspaceFixture.submit(sink, job, 7402, "head", "N1", GONE, Side.BASE, 2);

        Map<String, JsonNode> files =
                byPath(api.get("/api/prs/{n}/files", "/api/prs/7402/files").json());
        assertThat(files.get(SERVICE).get("findingCount").asInt()).isEqualTo(2);
        assertThat(files.get(GONE).get("findingCount").asInt()).isEqualTo(1);
        assertThat(files.get(ADDED).has("findingCount")).isFalse();
    }

    @Test
    void hunkStartsAreAsGitPrintsThem() {
        snapshots.save(snapshot(7403, "head", SYNCED));

        JsonNode added = diff(7403, ADDED);
        assertThat(hunkHeader(added.get("hunks").get(0))).isEqualTo("-0,0 +1,3");
        assertThat(added.get("mergeBase").asString()).isEqualTo(sha("base").hex());
        assertThat(added.get("head").asString()).isEqualTo(sha("head").hex());

        JsonNode gone = diff(7403, GONE);
        assertThat(hunkHeader(gone.get("hunks").get(0))).isEqualTo("-1,5 +0,0");

        JsonNode service = diff(7403, SERVICE);
        List<String> headers = StreamSupport.stream(service.get("hunks").spliterator(), false)
                .map(DiffApiTest::hunkHeader)
                .toList();
        assertThat(headers).containsExactly("-2,7 +2,7", "-18,6 +18,8");
        JsonNode changed = service.get("hunks").get(0).get("lines").get(3);
        assertThat(changed.get("kind").asString()).isEqualTo("REMOVED");
        assertThat(changed.get("baseLine").asInt()).isEqualTo(5);
        assertThat(changed.has("headLine")).isFalse();
        assertThat(changed.get("text").asString()).isEqualTo("service line 5");
    }

    @Test
    void aRenameIsFoundByEitherPath() {
        snapshots.save(snapshot(7404, "head", SYNCED));

        JsonNode byNew = diff(7404, RENAMED);
        JsonNode byOld = diff(7404, OLD);
        assertThat(byNew.get("basePath").asString()).isEqualTo(OLD);
        assertThat(byOld.get("path").asString()).isEqualTo(RENAMED);
    }

    @Test
    void aHugeDiffIsSentWithoutHunks() {
        snapshots.save(snapshot(7405, "head", SYNCED));

        JsonNode generated = diff(7405, GENERATED);
        assertThat(generated.get("tooLarge").asBoolean()).isTrue();
        assertThat(generated.get("hunks").size()).isZero();
        assertThat(diff(7405, SERVICE).has("tooLarge")).isFalse();
    }

    @Test
    void unknownPathsHeadsAndPrsAreProblems() {
        snapshots.save(snapshot(7406, "head", SYNCED));

        assertThat(api.get("/api/prs/{n}/diff", "/api/prs/7406/diff?path=README.md")
                        .status())
                .as("a file the PR does not change")
                .isEqualTo(404);
        assertThat(api.get("/api/prs/{n}/diff", "/api/prs/7406/diff?path=" + encode("../etc/passwd"))
                        .status())
                .isEqualTo(400);
        assertThat(api.get("/api/prs/{n}/diff", "/api/prs/7406/diff?path=" + encode("/etc/passwd"))
                        .status())
                .isEqualTo(400);
        assertThat(api.get("/api/prs/{n}/diff", "/api/prs/7406/diff").status())
                .as("no path")
                .isEqualTo(400);
        assertThat(api.get(
                                "/api/prs/{n}/files",
                                "/api/prs/7406/files?head=" + sha("head2").hex())
                        .status())
                .as("a head never synced for this PR")
                .isEqualTo(404);
        assertThat(api.get("/api/prs/{n}/files", "/api/prs/7406/files?head=abc").status())
                .isEqualTo(404);
        assertThat(api.get("/api/prs/{n}/files", "/api/prs/7499/files").status())
                .isEqualTo(404);
    }

    @Test
    void aViewedMarkHoldsUntilTheFileChanges() {
        snapshots.save(snapshot(7407, "head", SYNCED));
        String head = sha("head").hex();

        assertThat(viewed(7407, head, SERVICE)).isFalse();
        assertThat(setViewed(7407, head, SERVICE, true).status()).isEqualTo(200);
        assertThat(setViewed(7407, head, RENAMED, true).status()).isEqualTo(200);
        assertThat(setViewed(7407, head, GONE, true).status()).isEqualTo(200);
        assertThat(viewed(7407, head, SERVICE)).isTrue();
        assertThat(byPath(api.get("/api/prs/{n}/files", "/api/prs/7407/files").json())
                        .get(SERVICE)
                        .get("viewed")
                        .asBoolean())
                .isTrue();

        // A new push changes the service only: its mark lapses, the others hold
        snapshots.save(snapshot(7407, "head2", SYNCED.plusSeconds(60)));
        String head2 = sha("head2").hex();
        assertThat(viewed(7407, head2, SERVICE)).isFalse();
        assertThat(viewed(7407, head2, RENAMED)).isTrue();
        assertThat(viewed(7407, head2, GONE)).isTrue();
        Map<String, JsonNode> files =
                byPath(api.get("/api/prs/{n}/files", "/api/prs/7407/files").json());
        assertThat(files.get(SERVICE).get("viewed").asBoolean()).isFalse();
        assertThat(files.get(RENAMED).get("viewed").asBoolean()).isTrue();
        // The earlier head still shows what was viewed there
        assertThat(viewed(7407, head, SERVICE)).isTrue();

        // Clearing the mark
        assertThat(setViewed(7407, head2, RENAMED, false).status()).isEqualTo(200);
        assertThat(viewed(7407, head2, RENAMED)).isFalse();
    }

    /**
     * F14-2: a mark is never stored as {@code head:missing}. A git failure is asked once more, and a second one
     * refuses the mark with 503 {@code DIFF_UNAVAILABLE}, which the UI shows as not saved.
     */
    @Test
    void aMarkGitCannotFingerprintIsRefusedNotStoredAsMissing() {
        snapshots.save(snapshot(7411, "head", SYNCED));
        String head = sha("head").hex();

        GIT_FAILURES.set(2);
        Api.Response refused = setViewed(7411, head, SERVICE, true);
        assertThat(refused.status()).as(refused.body()).isEqualTo(503);
        assertThat(refused.json().get("code").asString()).isEqualTo("DIFF_UNAVAILABLE");
        assertThat(viewed(7411, head, SERVICE)).isFalse();

        // One failure, as a git timeout under load: asked again, and the real fingerprint is kept
        GIT_FAILURES.set(1);
        assertThat(setViewed(7411, head, SERVICE, true).status()).isEqualTo(200);
        assertThat(viewed(7411, head, SERVICE)).isTrue();
    }

    @Test
    void viewedMarksAreKeptPerPr() {
        snapshots.save(snapshot(7408, "head", SYNCED));
        snapshots.save(snapshot(7409, "head", SYNCED));
        String head = sha("head").hex();

        setViewed(7408, head, SERVICE, true);
        assertThat(viewed(7408, head, SERVICE)).isTrue();
        assertThat(viewed(7409, head, SERVICE)).isFalse();
    }

    @Test
    void markingViewedNeedsTheSessionAndAFileOfThePr() {
        snapshots.save(snapshot(7410, "head", SYNCED));
        String head = sha("head").hex();

        int anonymous = api.withoutSession(
                HttpMethod.PUT, "/api/prs/7410/viewed?head=" + head + "&path=" + SERVICE, "{\"viewed\":true}");
        assertThat(anonymous).isEqualTo(403);
        assertThat(viewed(7410, head, SERVICE)).isFalse();

        assertThat(setViewed(7410, head, "README.md", true).status()).isEqualTo(404);
        assertThat(setViewed(7410, head, "../x", true).status()).isEqualTo(400);
        assertThat(api.put(
                                "/api/prs/{n}/viewed",
                                "/api/prs/7410/viewed?path=" + encode(SERVICE),
                                "{\"viewed\":\"yes please\"}")
                        .status())
                .isEqualTo(400);
    }

    private JsonNode diff(int pr, String path) {
        Api.Response response = api.get("/api/prs/{n}/diff", "/api/prs/" + pr + "/diff?path=" + encode(path));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private boolean viewed(int pr, String head, String path) {
        Api.Response response =
                api.get("/api/prs/{n}/viewed", "/api/prs/" + pr + "/viewed?head=" + head + "&path=" + encode(path));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json().get("viewed").asBoolean();
    }

    private Api.Response setViewed(int pr, String head, String path, boolean viewed) {
        return api.put(
                "/api/prs/{n}/viewed",
                "/api/prs/" + pr + "/viewed?head=" + head + "&path=" + encode(path),
                "{\"viewed\":" + viewed + "}");
    }

    private static String hunkHeader(JsonNode hunk) {
        return "-" + hunk.get("baseStart").asInt() + "," + hunk.get("baseCount").asInt() + " +"
                + hunk.get("headStart").asInt() + "," + hunk.get("headCount").asInt();
    }

    private static Map<String, JsonNode> byPath(JsonNode files) {
        return StreamSupport.stream(files.spliterator(), false)
                .collect(Collectors.toMap(f -> f.get("path").asString(), f -> f));
    }

    /** MockMvc encodes the query itself, so a path goes in as it is. */
    static String encode(String value) {
        return value;
    }
}
