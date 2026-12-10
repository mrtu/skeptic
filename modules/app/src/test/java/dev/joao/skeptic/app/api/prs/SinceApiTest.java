package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GIT;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.workflows.since.CommitLog;
import dev.joao.skeptic.workflows.since.SinceLastReview;
import dev.joao.skeptic.workflows.since.SinceLastReviews;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/prs/{n}/since} (UX §3.4) over the workspace repository in memory, validated against the contract:
 * the default {@code from} is the review file's head, another must be a commit the PR's snapshots pinned, a malformed
 * one is a 400, and a PR with no previous review is a 404 with its reason. Commit subjects and finding titles are
 * untrusted and come back as JSON strings.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({GateHandlerConfig.class, WorkspaceFixture.Beans.class, SinceApiTest.Since.class})
class SinceApiTest {

    static final Path REVIEWS = tempDir();
    static final Map<PrNumber, List<FindingView>> FINDINGS = new ConcurrentHashMap<>();
    static final CommitSha HOSTILE_COMMIT = CommitSha.of("e".repeat(40));

    /** The since reader over the repository in memory, a fixed commit log and findings the tests set. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Since {
        @Bean
        @Primary
        SinceLastReviews testSinceLastReviews(RebaseVerdicts verdicts) {
            // As git: a commit the repository lacks cannot be listed
            CommitLog commits = (to, excluded, limit) ->
                    excluded.stream().anyMatch(c -> GIT.resolve(c.hex()).isEmpty())
                            ? Optional.empty()
                            : Optional.of(new CommitLog.Listing(
                                    List.of(new SinceLastReview.Commit(
                                            HOSTILE_COMMIT,
                                            HOSTILE,
                                            "author " + HOSTILE,
                                            Instant.parse("2026-12-01T10:00:00Z"))),
                                    false));
            return new SinceLastReviews(new SinceLastReviews.Ports(
                    REVIEWS,
                    commits,
                    GIT,
                    GIT,
                    AnchorService.create(GIT, GIT, GIT),
                    verdicts,
                    pr -> FINDINGS.getOrDefault(pr, List.of())));
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    RebaseVerdicts verdicts;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-since-api").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void synced(int pr) {
        snapshots.save(WorkspaceFixture.snapshot(pr, "head", Instant.parse("2026-12-01T10:00:00Z")));
        snapshots.save(WorkspaceFixture.snapshot(pr, "head2", Instant.parse("2026-12-02T10:00:00Z")));
    }

    private static Anchor anchor(int line) {
        String text = WorkspaceFixture.line("head", SERVICE, line);
        try {
            String hash = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
            return new Anchor(
                    sha("head"),
                    RepoPath.of(SERVICE),
                    Side.HEAD,
                    LineRange.line(line),
                    hash,
                    AnchorRole.PRIMARY,
                    false);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FindingView finding(int pr, String key, String id, int line) {
        return new FindingView(
                FindingKey.of(key),
                PrNumber.of(pr),
                FindingFileId.parse(pr + "-" + id),
                Severity.WARNING,
                "Title " + HOSTILE,
                Introduced.INTRODUCED,
                FindingOrigin.FILE,
                FindingStatus.OPEN,
                List.of(anchor(line)),
                List.of());
    }

    private static List<String> texts(JsonNode array, String field) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(n -> n.get(field).asString())
                .toList();
    }

    @Test
    void byDefaultFromIsTheReviewFilesHeadAndToTheLatestSyncedHead() {
        synced(3501);
        WorkspaceFixture.writeReviewFile(REVIEWS, 3501, WorkspaceFixture.reviewFile(3501, "since"));
        FINDINGS.put(
                PrNumber.of(3501),
                List.of(
                        finding(3501, "01JF0000000000000000000002", "W2", 27),
                        finding(3501, "01JF0000000000000000000001", "W1", 10)));
        verdicts.record(new RebaseRecord(
                PrNumber.of(3501),
                sha("head"),
                sha("head2"),
                RebaseResult.SUBSTANTIVE,
                Instant.parse("2026-12-02T10:01:00Z")));

        JsonNode since = api.get("/api/prs/{n}/since", "/api/prs/3501/since").json();

        assertThat(since.get("from").asString()).isEqualTo(sha("head").hex());
        assertThat(since.get("to").asString()).isEqualTo(sha("head2").hex());
        assertThat(since.get("truncated").asBoolean()).isFalse();
        assertThat(since.get("commitsListed").asString()).isEqualTo("COMPLETE");
        assertThat(since.get("filesListed").asString()).isEqualTo("COMPLETE");
        assertThat(since.get("rebase").get("result").asString()).isEqualTo("SUBSTANTIVE");
        assertThat(since.get("rebase").get("from").asString())
                .isEqualTo(sha("head").hex());
        assertThat(since.get("rebase").get("recordedAt").asString()).isEqualTo("2026-12-02T10:01:00Z");
        JsonNode commit = since.get("commits").get(0);
        assertThat(commit.get("sha").asString()).isEqualTo(HOSTILE_COMMIT.hex());
        assertThat(commit.get("subject").asString()).isEqualTo(HOSTILE);
        assertThat(commit.get("author").asString()).isEqualTo("author " + HOSTILE);
        assertThat(commit.get("committedAt").asString()).isEqualTo("2026-12-01T10:00:00Z");
        JsonNode file = since.get("files").get(0);
        assertThat(since.get("files")).hasSize(1);
        assertThat(file.get("path").asString()).isEqualTo(SERVICE);
        assertThat(file.get("change").asString()).isEqualTo("MODIFIED");
        assertThat(file.get("additions").asInt()).isEqualTo(1);
        assertThat(file.get("deletions").asInt()).isEqualTo(1);
        assertThat(texts(since.get("findings"), "fileId")).containsExactly("3501-W1", "3501-W2");
        assertThat(texts(since.get("findings"), "anchorState")).containsExactly("UNCHANGED", "CODE_CHANGED");
        assertThat(texts(since.get("findings"), "key"))
                .containsExactly("01JF0000000000000000000001", "01JF0000000000000000000002");
        JsonNode first = since.get("findings").get(0);
        assertThat(first.get("title").asString()).isEqualTo("Title " + HOSTILE);
        assertThat(first.get("severity").asString()).isEqualTo("WARNING");
        assertThat(first.get("status").asString()).isEqualTo("OPEN");
    }

    @Test
    void listsGitCouldNotReadSayNotReadRatherThanEmpty() {
        // UX2-3 (FIX-27): the review file names a head the clone lacks, so neither list could be read
        synced(3506);
        String unknown = "0123456789".repeat(4);
        WorkspaceFixture.writeReviewFile(
                REVIEWS,
                3506,
                WorkspaceFixture.reviewFile(3506, "since").replace(sha("head").hex(), unknown));

        JsonNode since = api.get("/api/prs/{n}/since", "/api/prs/3506/since").json();

        assertThat(since.get("from").asString()).isEqualTo(unknown);
        assertThat(since.get("commits")).isEmpty();
        assertThat(since.get("files")).isEmpty();
        assertThat(since.get("truncated").asBoolean()).isTrue();
        assertThat(since.get("commitsListed").asString()).isEqualTo("UNREAD");
        assertThat(since.get("filesListed").asString()).isEqualTo("UNREAD");
    }

    @Test
    void anotherFromMustBeACommitTheSnapshotsPinned() {
        synced(3502);
        WorkspaceFixture.writeReviewFile(REVIEWS, 3502, WorkspaceFixture.reviewFile(3502, "since"));

        JsonNode fromHead = api.get(
                        "/api/prs/{n}/since",
                        "/api/prs/3502/since?from=" + sha("head").hex())
                .json();
        assertThat(fromHead.get("from").asString()).isEqualTo(sha("head").hex());
        assertThat(fromHead.has("rebase")).as("no verdict recorded").isFalse();
        // The snapshots' merge-base is pinned too
        JsonNode fromBase = api.get(
                        "/api/prs/{n}/since",
                        "/api/prs/3502/since?from=" + sha("base").hex())
                .json();
        assertThat(fromBase.get("from").asString()).isEqualTo(sha("base").hex());
        assertThat(texts(fromBase.get("files"), "path")).contains(SERVICE, WorkspaceFixture.ADDED);

        // In the repository, but no snapshot of the PR pinned it
        Api.Response other = api.get(
                "/api/prs/{n}/since", "/api/prs/3502/since?from=" + sha("other").hex());
        assertThat(other.status()).isEqualTo(404);
        assertThat(other.body()).contains("Not a commit a synced head of PR 3502 pinned");
    }

    @Test
    void aMalformedFromIsABadRequest() {
        synced(3504);
        for (String from : List.of("abc", sha("head").hex().toUpperCase(java.util.Locale.ROOT), "--all", "1234567")) {
            Api.Response response = api.get("/api/prs/{n}/since", "/api/prs/3504/since?from=" + from);
            assertThat(response.status()).as(from).isEqualTo(400);
            assertThat(response.body()).contains("from must be a full lowercase commit id");
        }
    }

    @Test
    void noPreviousReviewOrNoSyncIsNotFoundWithItsReason() {
        synced(3505);
        Api.Response none = api.get("/api/prs/{n}/since", "/api/prs/3505/since");
        assertThat(none.status()).isEqualTo(404);
        assertThat(none.body()).contains("PR 3505 has no previous review");

        Api.Response notSynced = api.get("/api/prs/{n}/since", "/api/prs/3599/since");
        assertThat(notSynced.status()).isEqualTo(404);
        assertThat(notSynced.body()).contains("PR 3599 is not synced");

        assertThat(api.get("/api/prs/{n}/since", "/api/prs/abc/since").status()).isEqualTo(404);

        // With a from, a PR with no review file is still compared
        Api.Response asked = api.get(
                "/api/prs/{n}/since", "/api/prs/3505/since?from=" + sha("head").hex());
        assertThat(asked.status()).isEqualTo(200);
        assertThat(asked.json().get("findings")).isEmpty();
    }
}
