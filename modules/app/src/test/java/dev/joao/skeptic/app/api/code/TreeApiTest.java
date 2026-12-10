package dev.joao.skeptic.app.api.code;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/code/{sha}/tree} (UX-3): one folder at a commit a synced PR pinned, folders first, at most
 * {@link TreeController#MAX_ENTRIES} entries. The path comes from the browser, so anything that could leave the
 * repository is a 400, and links and submodules are listed and never followed.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TreeApiTest.Beans.class)
class TreeApiTest {

    static final String HOSTILE = "<img src=x onerror=alert(1)> & \"q\"";
    static final InMemoryGit GIT = InMemoryGit.of(spec());

    @TestConfiguration(proxyBeanMethods = false)
    static class Beans {
        @Bean
        @Primary
        InMemoryGit treeGit() {
            return GIT;
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        PrNumber pr = PrNumber.of(7701);
        PrContext context = new PrContext(
                pr,
                "Tree",
                "someone",
                "body",
                "OPEN",
                "master",
                sha("base"),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        snapshots.save(new PrSnapshot(
                pr,
                "Tree",
                "someone",
                "https://github.com/example/repo/pull/7701",
                "master",
                sha("head"),
                sha("base"),
                sha("base"),
                Instant.parse("2026-12-01T10:00:00Z"),
                context));
    }

    private static RepoSpec spec() {
        Map<String, String> base = new LinkedHashMap<>();
        base.put("README.md", "readme\n");
        base.put("src/main/java/a/Service.java", "class Service {}\n");
        base.put("src/main/resources/app.yaml", "a: 1\n");
        base.put("src/Top.java", "class Top {}\n");
        Map<String, String> head = new LinkedHashMap<>(base);
        head.put("link", "src/main");
        head.put("src/out", "../../../../etc");
        head.put("vendor/lib", "0123456789abcdef0123456789abcdef01234567");
        head.put("names/" + HOSTILE, "x\n");
        for (int i = 0; i <= TreeController.MAX_ENTRIES; i++) {
            head.put("big/f" + String.format("%05d", i), "x\n");
        }
        head.put("big/zz-dir/inner.txt", "x\n");
        for (int i = 1; i <= TreeController.MAX_ENTRIES; i++) {
            head.put("exact/f" + String.format("%05d", i), "x\n");
        }
        return RepoSpec.builder()
                .commit("base", List.of(), base)
                .commit(
                        "head",
                        List.of("base"),
                        head,
                        Map.of("link", "120000", "src/out", "120000", "vendor/lib", "160000"))
                .change("other", "base", Map.of("secret/key.txt", "not pinned\n"))
                .build();
    }

    static CommitSha sha(String name) {
        return GIT.sha(name);
    }

    @Test
    void listsTheRootFoldersFirstThenByName() {
        JsonNode root = tree("head", null);
        assertThat(root.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(root.get("path").asString()).isEmpty();
        assertThat(root.get("truncated").asBoolean()).isFalse();
        assertThat(rows(root))
                .containsExactly(
                        "DIR big big",
                        "DIR exact exact",
                        "DIR names names",
                        "DIR src src",
                        "DIR vendor vendor",
                        "FILE README.md README.md",
                        "LINK link link");
    }

    @Test
    void listsANestedFolderWithPathsFromTheRoot() {
        JsonNode src = tree("head", "src");
        assertThat(src.get("path").asString()).isEqualTo("src");
        assertThat(rows(src)).containsExactly("DIR main src/main", "FILE Top.java src/Top.java", "LINK out src/out");
        assertThat(rows(tree("head", "src/main/java/a")))
                .containsExactly("FILE Service.java src/main/java/a/Service.java");
        assertThat(rows(tree("base", "src")))
                .as("the merge-base is pinned too")
                .containsExactly("DIR main src/main", "FILE Top.java src/Top.java");
    }

    @Test
    void linksAndSubmodulesAreListedAndNeverFollowed() {
        assertThat(rows(tree("head", "vendor"))).containsExactly("SUBMODULE lib vendor/lib");
        for (String path : List.of("link", "link/java", "src/out", "vendor/lib")) {
            assertThat(status(sha("head").hex(), path)).as(path).isEqualTo(404);
        }
    }

    @Test
    void aFolderOverTheLimitIsCutAndSaysSo() {
        JsonNode big = tree("head", "big");
        assertThat(big.get("truncated").asBoolean()).isTrue();
        assertThat(big.get("entries").size()).isEqualTo(TreeController.MAX_ENTRIES);
        assertThat(big.get("entries").get(0).get("name").asString())
                .as("the folder comes first, even though its name sorts last")
                .isEqualTo("zz-dir");
        assertThat(big.get("entries").get(1).get("name").asString()).isEqualTo("f00000");

        // exactly at the limit is not cut
        JsonNode exact = tree("head", "exact");
        assertThat(exact.get("truncated").asBoolean()).isFalse();
        assertThat(exact.get("entries").size()).isEqualTo(TreeController.MAX_ENTRIES);
    }

    @Test
    void untrustedNamesComeBackAsJsonStrings() {
        Api.Response response =
                api.get("/api/code/{sha}/tree", "/api/code/" + sha("head").hex() + "/tree?path=names");
        assertThat(response.contentType()).startsWith("application/json");
        assertThat(response.json().get("entries").get(0).get("name").asString()).isEqualTo(HOSTILE);
        assertThat(response.json().get("entries").get(0).get("path").asString()).isEqualTo("names/" + HOSTILE);
    }

    @Test
    void refusesCommitsNoSyncedPrPinned() {
        assertThat(status(sha("other").hex(), null))
                .as("in the repository, pinned by no PR")
                .isEqualTo(404);
        assertThat(status(sha("other").hex(), "secret")).isEqualTo(404);
        assertThat(status("abc", null)).isEqualTo(404);
        assertThat(status(sha("head").hex().toUpperCase(java.util.Locale.ROOT), null))
                .isEqualTo(404);
    }

    /**
     * Wave UXa review, UX-3 smaller: a listing's {@code path} is empty for the root, so a client that sends it back
     * asks for the root, not for a bad path.
     */
    @Test
    void anEmptyPathIsTheRoot() {
        String head = sha("head").hex();
        JsonNode root = tree("head", null);
        JsonNode echoed = tree("head", "");
        assertThat(echoed.get("path").asString()).isEmpty();
        assertThat(rows(echoed)).isEqualTo(rows(root));
        assertThat(status(head, "")).isEqualTo(200);
    }

    @Test
    void aPathThatIsNotAFolderIsNotFound() {
        String head = sha("head").hex();
        assertThat(status(head, "README.md")).as("a file").isEqualTo(404);
        assertThat(status(head, "missing")).isEqualTo(404);
        assertThat(status(head, "src/mai")).as("a prefix of a folder").isEqualTo(404);
    }

    @Test
    void refusesPathsThatCouldLeaveTheRepository() {
        String head = sha("head").hex();
        for (String path : List.of("..", "../etc", "src/../..", "/etc", "/", "./src", "src//main", "src/")) {
            assertThat(status(head, path)).as(path).isEqualTo(400);
        }
        for (String encoded : List.of("%2e%2e", "%2E%2E/etc", "src/%2e%2e/%2e%2e", "%2Fetc", "src%00", "%00")) {
            MockHttpServletResponse response = mvc.get()
                    .uri(URI.create("/api/code/" + head + "/tree?path=" + encoded))
                    .header("Host", "127.0.0.1:7779")
                    .exchange()
                    .getResponse();
            String body;
            try {
                body = response.getContentAsString();
            } catch (UnsupportedEncodingException e) {
                throw new AssertionError(e);
            }
            OpenApiContract.get()
                    .assertValid("GET", "/api/code/{sha}/tree", response.getStatus(), response.getContentType(), body);
            assertThat(response.getStatus()).as(encoded).isEqualTo(400);
            assertThat(response.getContentType()).as(encoded).startsWith("application/problem+json");
        }
    }

    private JsonNode tree(String commit, @org.jspecify.annotations.Nullable String path) {
        Api.Response response = api.get("/api/code/{sha}/tree", uri(sha(commit).hex(), path));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private int status(String sha, @org.jspecify.annotations.Nullable String path) {
        return api.get("/api/code/{sha}/tree", uri(sha, path)).status();
    }

    private static String uri(String sha, @org.jspecify.annotations.Nullable String path) {
        return "/api/code/" + sha + "/tree" + (path == null ? "" : "?path=" + path);
    }

    private static List<String> rows(JsonNode listing) {
        return StreamSupport.stream(listing.get("entries").spliterator(), false)
                .map(e -> e.get("kind").asString() + " " + e.get("name").asString() + " "
                        + e.get("path").asString())
                .toList();
    }
}
