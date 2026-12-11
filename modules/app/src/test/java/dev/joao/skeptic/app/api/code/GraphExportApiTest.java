package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.code.CodeFixture.API;
import static dev.joao.skeptic.app.api.code.CodeFixture.CODE;
import static dev.joao.skeptic.app.api.code.CodeFixture.PORT_GO;
import static dev.joao.skeptic.app.api.code.CodeFixture.RUN;
import static dev.joao.skeptic.app.api.code.CodeFixture.SERVICE_GO;
import static dev.joao.skeptic.app.api.code.CodeFixture.TEST_PATH;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * The graph export and the id map (GRF-3) over {@link CodeFixture}'s index, each response checked against the contract
 * and against the overlay builder's schemas, which the graph module keeps as test resources.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, CodeFixture.Beans.class})
class GraphExportApiTest {

    /** A commit no PR pinned. */
    static final CommitSha UNPINNED = CommitSha.of("e".repeat(40));

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    private final OpenApiContract contract = OpenApiContract.get();

    @BeforeEach
    void setUp() {
        snapshots.save(snapshot(7502, "head", Instant.parse("2026-12-01T10:00:00Z")));
        CODE.reset();
    }

    @AfterEach
    void tearDown() {
        CODE.reset();
    }

    @Test
    void theGraphOfAPinnedReadyCommitIsTheBuildersFormat() {
        Api.Response response = get("graph", sha("head"), "");

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.contentType()).startsWith("application/json");
        assertThat(builderSchema("skeptic-graph.v1.json").validate(response.json()))
                .isEmpty();
        JsonNode root = response.json();
        assertThat(root.get("format").asString()).isEqualTo("skeptic-graph");
        assertThat(root.get("version").asInt()).isEqualTo(1);
        assertThat(root.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(root.get("scope").asString()).isEmpty();
        assertThat(root.get("generatedBy").asString()).startsWith("Skeptic ");
        assertThat(root.get("generatedAt").asString()).isNotBlank();
        assertThat(ids(root.get("symbols"), "id")).contains(RUN, API, PORT_GO, SERVICE_GO);
        assertThat(edges(root.get("edges")))
                .contains(API + ">" + PORT_GO + ":resolved", API + ">" + SERVICE_GO + ":dispatch");
        assertThat(ids(root.get("entryPoints"), "symbol")).contains(API);
    }

    @Test
    void theIdMapOfAPinnedReadyCommitIsTheBuildersFormat() {
        Api.Response response = get("ids", sha("head"), "scope=" + q("src/main/java/a/Service.java"));

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(builderSchema("skeptic-ids.v1.json").validate(response.json()))
                .isEmpty();
        JsonNode root = response.json();
        assertThat(root.get("format").asString()).isEqualTo("skeptic-ids");
        assertThat(root.get("scope").asString()).isEqualTo(SERVICE);
        List<String> rows = new ArrayList<>();
        root.get("entries")
                .forEach(e -> rows.add(e.get("name").asString() + " "
                        + e.get("kind").asString() + " " + e.get("ids").get(0).asString()));
        assertThat(rows).contains("Service CLASS a.Service", "Service.run METHOD " + RUN);
        root.get("entries").forEach(e -> assertThat(e.get("file").asString()).isEqualTo(SERVICE));
    }

    @Test
    void aScopeKeepsWhatIsDeclaredUnderIt() {
        JsonNode root = get("graph", sha("head"), "scope=" + q("./src/test/")).json();

        assertThat(root.get("scope").asString()).isEqualTo("src/test");
        root.get("symbols").forEach(s -> assertThat(s.get("file").asString()).isEqualTo(TEST_PATH));
        assertThat(root.get("symbols")).isNotEmpty();
        assertThat(root.get("entryPoints")).isEmpty();
    }

    @Test
    void aCommitWhoseIndexIsNotReadyIsAConflictNamingItsState() {
        CODE.force(sha("head"), IndexStatus.State.INDEXING, 0.0, Map.of());
        for (String endpoint : List.of("graph", "ids")) {
            Api.Response indexing = get(endpoint, sha("head"), "");
            Api.Response notIndexed = get(endpoint, sha("tip"), "");

            assertThat(indexing.status()).as(endpoint).isEqualTo(409);
            assertThat(indexing.contentType()).startsWith("application/problem+json");
            assertThat(indexing.json().get("code").asString()).isEqualTo("INDEX_NOT_READY");
            assertThat(indexing.json().get("index").get("state").asString()).isEqualTo("INDEXING");
            assertThat(notIndexed.status()).as(endpoint).isEqualTo(409);
            assertThat(notIndexed.json().get("index").get("state").asString()).isEqualTo("NOT_INDEXED");
        }
        CODE.force(sha("head"), IndexStatus.State.FAILED, 0.0, Map.of());
        assertThat(get("graph", sha("head"), "")
                        .json()
                        .get("index")
                        .get("state")
                        .asString())
                .isEqualTo("FAILED");
    }

    @Test
    void aCommitWithAnIndexRunIsExportedThoughNoPrPinnedIt() {
        assertThat(get("graph", UNPINNED, "").status()).isEqualTo(404);

        CODE.force(UNPINNED, IndexStatus.State.READY, 1.0, Map.of());

        Api.Response response = get("graph", UNPINNED, "");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.json().get("commit").asString()).isEqualTo(UNPINNED.hex());
        assertThat(get("ids", UNPINNED, "").status()).isEqualTo(200);
    }

    @Test
    void anUnknownCommitOrABadScopeIsRefused() {
        for (String endpoint : List.of("graph", "ids")) {
            assertThat(request(endpoint, "/api/code/abc/" + endpoint).status())
                    .as(endpoint)
                    .isEqualTo(404);
            for (String scope : List.of("/etc", "src/../..", "a//b", "x".repeat(1025))) {
                assertThat(get(endpoint, sha("head"), "scope=" + q(scope)).status())
                        .as(endpoint + " " + scope)
                        .isEqualTo(400);
            }
        }
    }

    @Test
    void aBusyIndexIsA503ThatSaysTryAgain() {
        CODE.busy = true;
        for (String endpoint : List.of("graph", "ids")) {
            Api.Response response = get(endpoint, sha("head"), "");

            assertThat(response.status()).as(endpoint).isEqualTo(503);
            assertThat(response.json().get("code").asString()).isEqualTo("INDEX_BUSY");
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Schema builderSchema(String name) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("contracts/openapi.yaml"))) {
            dir = dir.getParent();
        }
        assertThat(dir).as("repository root").isNotNull();
        try {
            String text = Files.readString(
                    dir.resolve("modules/graph/src/test/resources").resolve(name));
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> ids(JsonNode array, String key) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get(key).asString()));
        return out;
    }

    private static List<String> edges(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(e -> out.add(e.get("from").asString() + ">" + e.get("to").asString() + ":"
                + e.get("resolution").asString()));
        return out;
    }

    private static String q(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Api.Response get(String endpoint, CommitSha commit, String query) {
        return request(endpoint, "/api/code/" + commit.hex() + "/" + endpoint + (query.isEmpty() ? "" : "?" + query));
    }

    private Api.Response request(String endpoint, String uri) {
        MockHttpServletResponse response = mvc.get()
                .uri(URI.create(uri))
                .header("Host", "127.0.0.1:7779")
                .exchange()
                .getResponse();
        String body;
        try {
            body = response.getContentAsString(StandardCharsets.UTF_8);
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
        contract.assertValid(
                "GET", "/api/code/{sha}/" + endpoint, response.getStatus(), response.getContentType(), body);
        return new Api.Response(response.getStatus(), response.getContentType(), body);
    }
}
