package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.ADDED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.BIG;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.BINARY;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.OLD;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.lines;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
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
 * {@code /api/code/{sha}/file} reads only commits a synced PR pinned, and only paths inside the repository. The
 * context is the one {@code DiffApiTest} uses.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(WorkspaceFixture.Beans.class)
class CodeApiTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        snapshots.save(snapshot(7501, "head", Instant.parse("2026-12-01T10:00:00Z")));
    }

    /** On the app before the index ran, the file says so, as the editor's notice needs (UI4-1). */
    @Test
    void aFileOfACommitNotIndexedYetSaysSo() {
        JsonNode atHead = file("head", ADDED);

        assertThat(atHead.get("index").get("commit").asString())
                .isEqualTo(sha("head").hex());
        assertThat(atHead.get("index").get("state").asString()).isEqualTo("NOT_INDEXED");
        assertThat(atHead.get("indexed").asBoolean()).isFalse();
    }

    @Test
    void readsAFileAtEachPinnedCommit() {
        JsonNode atHead = file("head", ADDED);
        assertThat(atHead.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(atHead.get("path").asString()).isEqualTo(ADDED);
        assertThat(atHead.get("binary").asBoolean()).isFalse();
        assertThat(atHead.get("content").asString()).isEqualTo(lines("added", 3));

        assertThat(file("base", OLD).get("content").asString()).isEqualTo(lines("old", 12));
        assertThat(file("tip", "README.md").get("content").asString()).isEqualTo("tip\n");
    }

    @Test
    void refusesCommitsNoSyncedPrPinned() {
        // In the repository, but no PR's head, merge-base or base tip
        assertThat(status(sha("other").hex(), "secret.txt")).isEqualTo(404);
        assertThat(status(sha("head2").hex(), SERVICE))
                .as("a later head never synced")
                .isEqualTo(404);
        assertThat(status("abc", SERVICE)).isEqualTo(404);
        assertThat(status(sha("head").hex().toUpperCase(java.util.Locale.ROOT), SERVICE))
                .isEqualTo(404);
    }

    @Test
    void refusesPathsOutsideTheRepository() {
        String head = sha("head").hex();
        for (String path : List.of("../etc/passwd", "/etc/passwd", "src/../../x", "./src", "src//x")) {
            Api.Response response = api.get("/api/code/{sha}/file", "/api/code/" + head + "/file?path=" + path);
            assertThat(response.status()).as(path).isEqualTo(400);
            assertThat(response.contentType()).as(path).startsWith("application/problem+json");
        }
        assertThat(api.get("/api/code/{sha}/file", "/api/code/" + head + "/file")
                        .status())
                .isEqualTo(400);
        assertThat(status(head, "src/main/java/a/Missing.java")).isEqualTo(404);
    }

    @Test
    void binaryAndOversizedFilesComeWithoutContent() {
        JsonNode binary = file("head", BINARY);
        assertThat(binary.get("binary").asBoolean()).isTrue();
        assertThat(binary.has("content")).isFalse();

        JsonNode big = file("head", BIG);
        assertThat(big.get("tooLarge").asBoolean()).isTrue();
        assertThat(big.has("content")).isFalse();
    }

    @Test
    void contentIsUtf8OrTreatedAsBinary() {
        assertThat(CodeController.isBinary("a\0b".getBytes(StandardCharsets.UTF_8)))
                .isTrue();
        byte[] lateNul = new byte[CodeController.BINARY_PROBE + 1];
        java.util.Arrays.fill(lateNul, (byte) 'a');
        lateNul[CodeController.BINARY_PROBE] = 0;
        assertThat(CodeController.isBinary(lateNul))
                .as("past the probe, as git")
                .isFalse();
        assertThat(CodeController.utf8("café  ".getBytes(StandardCharsets.UTF_8)))
                .contains("café  ");
        assertThat(CodeController.utf8(new byte[] {(byte) 0xff, (byte) 0xfe})).isEmpty();
    }

    private JsonNode file(String commit, String path) {
        Api.Response response =
                api.get("/api/code/{sha}/file", "/api/code/" + sha(commit).hex() + "/file?path=" + path);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private int status(String sha, String path) {
        return api.get("/api/code/{sha}/file", "/api/code/" + sha + "/file?path=" + path)
                .status();
    }
}
