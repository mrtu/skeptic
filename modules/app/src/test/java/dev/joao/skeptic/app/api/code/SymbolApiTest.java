package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.code.CodeFixture.CODE;
import static dev.joao.skeptic.app.api.code.CodeFixture.HELPER;
import static dev.joao.skeptic.app.api.code.CodeFixture.SIZE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
 * {@code GET /api/code/{sha}/symbol}: a symbol's declaration by id over {@link CodeFixture}'s index, every response
 * validated against the contract.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, CodeFixture.Beans.class})
class SymbolApiTest {

    private static final String SYMBOL = "/api/code/{sha}/symbol";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @BeforeEach
    void setUp() {
        snapshots.save(snapshot(7601, "head", Instant.parse("2026-12-01T10:00:00Z")));
        CODE.reset();
    }

    @AfterEach
    void tearDown() {
        CODE.reset();
    }

    /** The query is sent already encoded: a symbol id holds {@code #} and parentheses a template would encode twice. */
    private Api.Response get(String commit, String symbol) {
        String uri = "/api/code/" + commit + "/symbol?symbol="
                + URLEncoder.encode(symbol, StandardCharsets.UTF_8).replace("+", "%20");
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
        OpenApiContract.get().assertValid("GET", SYMBOL, response.getStatus(), response.getContentType(), body);
        return new Api.Response(response.getStatus(), response.getContentType(), body);
    }

    @Test
    void aDeclaredSymbolIsItsDeclarationWithPathAndLines() {
        Api.Response response = get(sha("head").hex(), HELPER);

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode answer = response.json();
        assertThat(answer.get("index").get("state").asString()).isEqualTo("READY");
        JsonNode symbol = answer.get("symbol");
        assertThat(symbol.get("id").asString()).isEqualTo(HELPER);
        assertThat(symbol.get("path").asString()).isEqualTo(SERVICE);
        assertThat(symbol.get("lines").get("start").asInt()).isEqualTo(12);
        assertThat(symbol.get("lines").get("end").asInt()).isEqualTo(15);
    }

    @Test
    void aLibrarySymbolHasNoDeclarationAndIsNoError() {
        Api.Response response = get(sha("head").hex(), SIZE);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.json().has("symbol")).isFalse();
        assertThat(response.json().get("index").get("state").asString()).isEqualTo("READY");
    }

    @Test
    void anIndexThatIsNotReadyReadsNothingAndSaysSo() {
        CODE.force(sha("head"), IndexStatus.State.INDEXING, 0, Map.of());

        Api.Response response = get(sha("head").hex(), HELPER);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.json().has("symbol")).isFalse();
        assertThat(response.json().get("index").get("state").asString()).isEqualTo("INDEXING");
        assertThat(get(sha("tip").hex(), HELPER)
                        .json()
                        .get("index")
                        .get("state")
                        .asString())
                .as("tip is pinned but not indexed")
                .isEqualTo("NOT_INDEXED");
    }

    @Test
    void anUnpinnedCommitIsNotFoundAndABadIdIsABadRequest() {
        assertThat(get(sha("other").hex(), HELPER).status()).isEqualTo(404);
        assertThat(get("not-a-sha", HELPER).status()).isEqualTo(404);
        assertThat(get(sha("head").hex(), "x".repeat(2049)).status()).isEqualTo(400);
    }

    @Test
    void aBusyIndexIsUnavailable() {
        CODE.busy = true;
        try {
            assertThat(get(sha("head").hex(), HELPER).status()).isEqualTo(503);
        } finally {
            CODE.busy = false;
        }
    }
}
