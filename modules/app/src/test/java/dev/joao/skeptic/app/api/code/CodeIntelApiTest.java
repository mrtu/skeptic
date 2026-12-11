package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.code.CodeFixture.API;
import static dev.joao.skeptic.app.api.code.CodeFixture.CODE;
import static dev.joao.skeptic.app.api.code.CodeFixture.DOCUMENTED;
import static dev.joao.skeptic.app.api.code.CodeFixture.FAN;
import static dev.joao.skeptic.app.api.code.CodeFixture.HELPER;
import static dev.joao.skeptic.app.api.code.CodeFixture.HELPER_CALL;
import static dev.joao.skeptic.app.api.code.CodeFixture.HOT;
import static dev.joao.skeptic.app.api.code.CodeFixture.LONELY;
import static dev.joao.skeptic.app.api.code.CodeFixture.OLD;
import static dev.joao.skeptic.app.api.code.CodeFixture.PORT_GO;
import static dev.joao.skeptic.app.api.code.CodeFixture.RUN;
import static dev.joao.skeptic.app.api.code.CodeFixture.SERVICE_GO;
import static dev.joao.skeptic.app.api.code.CodeFixture.SIZE;
import static dev.joao.skeptic.app.api.code.CodeFixture.SIZE_CALL;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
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
 * The code intelligence endpoints over {@link CodeFixture}'s index, each response checked against the contract by
 * {@link Api}. They read only commits a synced PR pinned, carry the index state on every answer, and say when a list
 * was cut or a search found nothing.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, CodeFixture.Beans.class})
class CodeIntelApiTest {

    /** Every code intelligence operation, by its contract template. */
    static final List<String> OPERATIONS = List.of(
            "/api/code/{sha}/definition",
            "/api/code/{sha}/hover",
            "/api/code/{sha}/references",
            "/api/code/{sha}/callers",
            "/api/code/{sha}/callees",
            "/api/code/{sha}/overrides",
            "/api/code/{sha}/entry-paths",
            "/api/code/{sha}/graph-diff");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    private final OpenApiContract contract = OpenApiContract.get();

    @BeforeEach
    void setUp() {
        snapshots.save(snapshot(7501, "head", Instant.parse("2026-12-01T10:00:00Z")));
        CODE.reset();
    }

    @AfterEach
    void tearDown() {
        CODE.reset();
    }

    // ---------------------------------------------------------------- position endpoints

    @Test
    void definitionFollowsTheReferenceUnderTheCursor() {
        JsonNode answer = ok("definition", "head", position(SERVICE, HELPER_CALL, 3));

        assertReady(answer.get("index"), "head");
        JsonNode symbol = answer.get("symbol");
        assertThat(symbol.get("id").asString()).isEqualTo(HELPER);
        assertThat(symbol.get("kind").asString()).isEqualTo("METHOD");
        assertThat(symbol.get("path").asString()).isEqualTo(SERVICE);
        assertThat(symbol.get("lines").get("start").asInt()).isEqualTo(12);
        assertThat(symbol.get("lines").get("end").asInt()).isEqualTo(15);
        assertThat(symbol.get("namePosition").get("line").asInt()).isEqualTo(12);
        assertThat(symbol.get("enclosing").asString()).isEqualTo("a.Service");
    }

    @Test
    void definitionOfADeclarationIsItselfAndOfALibraryCallIsAbsent() {
        assertThat(ok("definition", "head", position(SERVICE, 12, 3))
                        .get("symbol")
                        .get("id")
                        .asString())
                .isEqualTo(HELPER);

        JsonNode library = ok("definition", "head", position(SERVICE, SIZE_CALL, 6));
        assertReady(library.get("index"), "head");
        assertThat(library.has("symbol")).as("never the enclosing run()").isFalse();
        assertThat(ok("definition", "head", position("src/main/java/a/Nowhere.java", 1, 1))
                        .has("symbol"))
                .isFalse();
    }

    @Test
    void hoverCarriesTheSignatureAndUntrustedJavadocAsText() {
        JsonNode hover = ok("hover", "head", position(SERVICE, 26, 20)).get("hover");

        assertThat(hover.get("signature").asString()).isEqualTo("public void documented()");
        assertThat(hover.get("javadoc").asString()).isEqualTo(HOSTILE);
        JsonNode symbol = hover.get("symbol");
        assertThat(symbol.get("id").asString()).isEqualTo(DOCUMENTED);
        assertThat(symbol.get("modifiers").toString()).isEqualTo("[\"final\",\"public\"]");
        assertThat(symbol.get("annotations").toString()).isEqualTo("[\"java.lang.Deprecated\"]");
        assertThat(symbol.get("namePosition").get("column").asInt()).isEqualTo(17);
        assertThat(symbol.get("namePosition").get("endColumn").asInt()).isEqualTo(27);

        JsonNode nothing = ok("hover", "head", position(SERVICE, SIZE_CALL, 6));
        assertThat(nothing.has("hover")).isFalse();
        assertReady(nothing.get("index"), "head");
    }

    @Test
    void referencesOfTheSymbolUnderTheCursorIncludingALibraryOne() {
        JsonNode helper = ok("references", "head", position(SERVICE, HELPER_CALL, 1));
        assertThat(helper.get("symbol").asString()).isEqualTo(HELPER);
        assertThat(helper.get("truncated").asBoolean()).isFalse();
        assertThat(helper.get("references")).hasSize(1);
        JsonNode reference = helper.get("references").get(0);
        assertThat(reference.get("from").asString()).isEqualTo(RUN);
        assertThat(reference.get("target").asString()).isEqualTo(HELPER);
        assertThat(reference.get("kind").asString()).isEqualTo("CALL");
        assertThat(reference.get("line").asInt()).isEqualTo(HELPER_CALL);
        assertThat(reference.get("confidence").asString()).isEqualTo("RESOLVED");

        // From the name of helper() in its declaration, outside any reference
        assertThat(ok("references", "head", position(SERVICE, 12, 2))
                        .get("symbol")
                        .asString())
                .isEqualTo(HELPER);

        JsonNode size = ok("references", "head", position(SERVICE, SIZE_CALL, 5));
        assertThat(size.get("symbol").asString()).isEqualTo(SIZE);
        assertThat(size.get("references").get(0).get("column").asInt()).isEqualTo(5);
        assertThat(size.get("references").get(0).get("endColumn").asInt()).isEqualTo(9);

        JsonNode nothing = ok("references", "head", position("src/main/java/a/Nowhere.java", 1, 1));
        assertThat(nothing.has("symbol")).isFalse();
        assertThat(nothing.get("references")).isEmpty();
    }

    @Test
    void referencesAtTheResultLimitAreTruncated() {
        JsonNode hot = ok("references", "head", position(CodeFixture.HOT_PATH, 2, 1));

        assertThat(hot.get("symbol").asString()).isEqualTo(HOT);
        assertThat(hot.get("references")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(hot.get("truncated").asBoolean()).isTrue();
    }

    // ---------------------------------------------------------------- symbol endpoints

    @Test
    void callersCarryConfidenceViaAndTheCallersEntryPoint() {
        JsonNode answer = ok("callers", "head", "symbol=" + q(SERVICE_GO));

        assertReady(answer.get("index"), "head");
        assertThat(answer.get("symbol").asString()).isEqualTo(SERVICE_GO);
        assertThat(answer.get("declared").asBoolean()).isTrue();
        assertThat(answer.get("truncated").asBoolean()).isFalse();
        assertThat(answer.has("emptyReasons")).isFalse();
        JsonNode site = answer.get("sites").get(0);
        assertThat(site.get("caller").asString()).isEqualTo(API);
        assertThat(site.get("callee").asString()).isEqualTo(SERVICE_GO);
        assertThat(site.get("confidence").asString()).isEqualTo("DISPATCH");
        assertThat(site.get("via").asString()).isEqualTo(PORT_GO);
        assertThat(site.get("depth").asInt()).isEqualTo(1);
        JsonNode entry = site.get("callerEntryPoint");
        assertThat(entry.get("kind").asString()).isEqualTo("REST");
        assertThat(entry.get("displayName").asString()).isEqualTo("GET /api/a");
        assertThat(entry.get("detail").get("verb").asString()).isEqualTo("GET");
    }

    @Test
    void callersFollowTheDepth() {
        assertThat(callers(HELPER, "")).containsExactly(RUN + "@1", API + "@2");
        assertThat(callers(HELPER, "&depth=1")).containsExactly(RUN + "@1");
        JsonNode direct = ok("callers", "head", "symbol=" + q(HELPER) + "&depth=1");
        assertThat(direct.get("sites").get(0).has("via")).isFalse();
        assertThat(direct.get("sites").get(0).has("callerEntryPoint")).isFalse();
    }

    @Test
    void callersSearchThreeLevelsAndPathsEightByDefault() {
        List<String> found = callers(CodeFixture.deep(0), "");
        assertThat(found).contains(CodeFixture.deep(3) + "@3").doesNotContain(CodeFixture.deep(4) + "@4");

        JsonNode paths = ok("entry-paths", "head", "symbol=" + q(CodeFixture.deep(0)));
        assertThat(paths.get("paths")).hasSize(1);
        JsonNode path = paths.get("paths").get(0);
        assertThat(path.get("entryPoint").get("kind").asString()).isEqualTo("MAIN");
        assertThat(path.get("steps")).hasSize(8);
        assertThat(ok("entry-paths", "head", "symbol=" + q(CodeFixture.deep(0)) + "&depth=7")
                        .get("paths"))
                .isEmpty();
    }

    @Test
    void noCallersFoundComesWithItsReasonsNeverAsDeadCode() {
        CODE.force(sha("head"), IndexStatus.State.READY, 0.873, Map.of("io.gen", 40, "io.ext", 2, "io.mid", 7, "z", 1));

        JsonNode answer = ok("callers", "head", "symbol=" + q(LONELY));

        assertThat(answer.get("sites")).isEmpty();
        assertThat(answer.get("truncated").asBoolean()).isFalse();
        List<String> reasons = strings(answer.get("emptyReasons"));
        assertThat(reasons).anyMatch(r -> r.startsWith("Not proof of dead code"));
        assertThat(reasons).anyMatch(r -> r.startsWith("Reflection"));
        assertThat(reasons).anyMatch(r -> r.startsWith("Spring or framework wiring"));
        assertThat(reasons)
                .anyMatch(r -> r.endsWith(" 87.3% of call sites resolved at this commit, most unresolved under"
                        + " io.gen (40), io.mid (7), io.ext (2)."));
        JsonNode index = answer.get("index");
        assertThat(index.get("resolutionRate").asDouble()).isEqualTo(0.873);
        assertThat(index.get("files").asInt()).isEqualTo(7);
        assertThat(index.get("unresolvedTypes").get("io.gen").asInt()).isEqualTo(40);
    }

    @Test
    void callersOfALibraryMethodAreListedAsUndeclared() {
        JsonNode answer = ok("callers", "head", "symbol=" + q(SIZE));

        assertThat(answer.get("declared").asBoolean()).isFalse();
        assertThat(answer.get("sites").get(0).get("caller").asString()).isEqualTo(RUN);
    }

    @Test
    void callersAndCalleesAtTheResultLimitAreTruncated() {
        JsonNode callers = ok("callers", "head", "symbol=" + q(HOT));
        assertThat(callers.get("sites")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(callers.get("truncated").asBoolean()).isTrue();
        assertThat(callers.has("emptyReasons")).isFalse();

        JsonNode callees = ok("callees", "head", "symbol=" + q(FAN));
        assertThat(callees.get("sites")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(callees.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void listsOfExactlyTheResultLimitAreComplete() {
        JsonNode references = ok("references", "head", position(CodeFixture.THREE_PATH, 2, 1));
        assertThat(references.get("symbol").asString()).isEqualTo(CodeFixture.THREE);
        assertThat(references.get("references")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(references.get("truncated").asBoolean()).isFalse();

        JsonNode callees = ok("callees", "head", "symbol=" + q(CodeFixture.THREE_FAN));
        assertThat(callees.get("sites")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(callees.get("truncated").asBoolean()).isFalse();

        JsonNode overrides = ok("overrides", "head", "symbol=" + q(CodeFixture.THREE_OVER));
        assertThat(overrides.get("overrides")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(overrides.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void overridesOverTheResultLimitAreTruncated() {
        JsonNode overrides = ok("overrides", "head", "symbol=" + q(CodeFixture.HOT_OVER));

        assertThat(overrides.get("overrides")).hasSize(CodeFixture.MAX_RESULTS);
        assertThat(overrides.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void emptyCallersAndPathsNameTheFilesTheIndexSkipped() {
        CODE.forceSkipped(sha("head"), 2);

        for (String endpoint : List.of("callers", "entry-paths")) {
            List<String> reasons =
                    strings(ok(endpoint, "head", "symbol=" + q(LONELY)).get("emptyReasons"));
            assertThat(reasons)
                    .as(endpoint)
                    .anyMatch(r -> r.startsWith("Skipped files: 2 source files at this commit could not be indexed"));
        }
        CODE.reset();
        assertThat(strings(ok("callers", "head", "symbol=" + q(LONELY)).get("emptyReasons")))
                .noneMatch(r -> r.startsWith("Skipped files"));
    }

    @Test
    void calleesInSourceOrder() {
        JsonNode answer = ok("callees", "head", "symbol=" + q(RUN));

        assertReady(answer.get("index"), "head");
        assertThat(answer.get("declared").asBoolean()).isTrue();
        assertThat(answer.get("truncated").asBoolean()).isFalse();
        assertThat(answer.has("emptyReasons")).isFalse();
        List<String> callees = new ArrayList<>();
        answer.get("sites").forEach(s -> callees.add(s.get("callee").asString()));
        assertThat(callees).containsExactly(HELPER, SIZE);

        JsonNode none = ok("callees", "head", "symbol=" + q(LONELY));
        assertThat(none.get("sites")).isEmpty();
        assertThat(none.has("emptyReasons")).isFalse();
    }

    @Test
    void overridesInBothDirections() {
        JsonNode up = ok("overrides", "head", "symbol=" + q(SERVICE_GO));
        assertReady(up.get("index"), "head");
        assertThat(up.get("symbol").asString()).isEqualTo(SERVICE_GO);
        assertThat(up.get("overrides").get(0).get("id").asString()).isEqualTo(PORT_GO);
        assertThat(up.get("overrides").get(0).get("path").asString()).isEqualTo(WorkspaceFixture.ADDED);
        assertThat(up.get("truncated").asBoolean()).isFalse();

        JsonNode down = ok("overrides", "head", "symbol=" + q(PORT_GO));
        assertThat(down.get("overrides").get(0).get("id").asString()).isEqualTo(SERVICE_GO);

        assertThat(ok("overrides", "head", "symbol=" + q(LONELY)).get("overrides"))
                .isEmpty();
    }

    @Test
    void entryPathsRunFromTheEntryPointDown() {
        JsonNode answer = ok("entry-paths", "head", "symbol=" + q(HELPER));

        assertReady(answer.get("index"), "head");
        assertThat(answer.get("truncated").asBoolean()).isFalse();
        assertThat(answer.has("emptyReasons")).isFalse();
        JsonNode path = answer.get("paths").get(0);
        assertThat(path.get("entryPoint").get("symbol").asString()).isEqualTo(API);
        List<String> steps = new ArrayList<>();
        path.get("steps")
                .forEach(s -> steps.add(
                        s.get("caller").asString() + ">" + s.get("callee").asString()));
        assertThat(steps).containsExactly(API + ">" + RUN, RUN + ">" + HELPER);

        assertThat(ok("entry-paths", "head", "symbol=" + q(HELPER) + "&depth=1").get("paths"))
                .as("the entry point is two calls up")
                .isEmpty();
    }

    /** A wrapper is counted, not traced, and its callers carry the same marker, both as the contract says (GRF-2). */
    @Test
    void aCrossCuttingSymbolIsCountedNotTraced() {
        JsonNode paths = ok("entry-paths", "head", "symbol=" + q(CodeFixture.SYNC));

        assertThat(paths.get("paths")).isEmpty();
        assertThat(paths.has("emptyReasons"))
                .as("no path is the answer, not a search that found none")
                .isFalse();
        JsonNode marker = paths.get("crossCutting");
        assertThat(marker.get("symbol").asString()).isEqualTo(CodeFixture.SYNC);
        assertThat(marker.get("kind").asString()).isEqualTo("GRAPHQL_WRAPPER");
        assertThat(marker.get("wraps").asInt()).isEqualTo(1);
        assertThat(strings(marker.get("wrappedKinds"))).containsExactly("REST");
        assertThat(marker.get("sample").get(0).get("symbol").asString()).isEqualTo(CodeFixture.WRAPPED);
        assertThat(marker.get("sample").get(0).get("detail").get("wrapper").asString())
                .isEqualTo(CodeFixture.SYNC);
        assertThat(marker.get("note").asString()).contains("(1)");

        JsonNode callers = ok("callers", "head", "symbol=" + q(CodeFixture.SYNC));
        assertThat(callers.get("crossCutting").get("wraps").asInt()).isEqualTo(1);
    }

    @Test
    void aSearchThatClimbsIntoACrossCuttingSymbolStopsThereAndNamesIt() {
        JsonNode answer = ok("entry-paths", "head", "symbol=" + q(CodeFixture.WRAP_LOG));

        assertThat(answer.get("paths")).isEmpty();
        assertThat(answer.get("crossCutting").get("symbol").asString()).isEqualTo(CodeFixture.SYNC);
        assertThat(answer.has("emptyReasons"))
                .as("its own search found nothing")
                .isTrue();
        assertThat(ok("callers", "head", "symbol=" + q(CodeFixture.WRAP_LOG)).has("crossCutting"))
                .isFalse();
    }

    @Test
    void aSymbolThatIsNotCrossCuttingHasNoMarker() {
        assertThat(ok("entry-paths", "head", "symbol=" + q(HELPER)).has("crossCutting"))
                .isFalse();
        assertThat(ok("callers", "head", "symbol=" + q(HELPER)).has("crossCutting"))
                .isFalse();
    }

    @Test
    void noEntryPathComesWithItsReasons() {
        JsonNode answer = ok("entry-paths", "base", "symbol=" + q(HELPER));

        assertThat(answer.get("paths")).isEmpty();
        assertThat(strings(answer.get("emptyReasons"))).anyMatch(r -> r.startsWith("Not proof of dead code"));
    }

    @Test
    void unknownSymbolsAreNotFoundNeverAnEmptyList() {
        for (String endpoint : List.of("callers", "callees", "overrides", "entry-paths")) {
            Api.Response response = get(endpoint, "head", "symbol=" + q("a.Nope#x()"));
            assertThat(response.status()).as(endpoint).isEqualTo(404);
            assertThat(response.contentType()).as(endpoint).startsWith("application/problem+json");
        }
        // Declared only at base
        assertThat(get("callers", "head", "symbol=" + q(OLD)).status()).isEqualTo(404);
        assertThat(get("callers", "base", "symbol=" + q(OLD)).status()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- graph diff

    @Test
    void graphDiffComparesTwoPinnedCommits() {
        JsonNode diff = ok("graph-diff", "head", "base=" + sha("base").hex());

        assertReady(diff.get("index"), "head");
        assertReady(diff.get("baseIndex"), "base");
        assertThat(edges(diff.get("added"))).containsExactly(API + ">" + RUN + ":CALL");
        assertThat(edges(diff.get("removed"))).containsExactly(RUN + ">" + OLD + ":CALL");
        assertThat(diff.get("truncated").asBoolean()).isFalse();
        assertThat(diff.get("notReady")).isEmpty();

        JsonNode reverse = ok("graph-diff", "base", "base=" + sha("head").hex());
        assertThat(edges(reverse.get("added"))).containsExactly(RUN + ">" + OLD + ":CALL");

        JsonNode helperOnly = ok("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q(HELPER));
        assertThat(helperOnly.get("added")).isEmpty();
        assertThat(helperOnly.get("removed")).isEmpty();
        JsonNode oldOnly = ok("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q(OLD));
        assertThat(edges(oldOnly.get("removed"))).containsExactly(RUN + ">" + OLD + ":CALL");
        assertThat(oldOnly.get("added")).isEmpty();
    }

    @Test
    void graphDiffAgainstACommitThatIsNotIndexedNamesIt() {
        JsonNode diff = ok("graph-diff", "head", "base=" + sha("tip").hex());

        assertThat(diff.get("baseIndex").get("state").asString()).isEqualTo("NOT_INDEXED");
        assertThat(diff.get("baseIndex").get("commit").asString())
                .isEqualTo(sha("tip").hex());
        assertReady(diff.get("index"), "head");
        assertThat(strings(diff.get("notReady"))).containsExactly(sha("tip").hex());
        assertThat(diff.get("added")).isEmpty();
        assertThat(diff.get("removed")).isEmpty();
    }

    // ---------------------------------------------------------------- index states

    @Test
    void aCommitThatIsNotIndexedSaysSoOnEveryEndpoint() {
        for (String endpoint : List.of("definition", "hover", "references")) {
            JsonNode answer = ok(endpoint, "tip", position(SERVICE, HELPER_CALL, 3));
            assertNotIndexed(answer.get("index"), endpoint);
        }
        for (String endpoint : List.of("callers", "callees", "overrides", "entry-paths")) {
            // Not a 404 although the symbol is unknown there: nothing can be known without an index
            JsonNode answer = ok(endpoint, "tip", "symbol=" + q("a.Nope#x()"));
            assertNotIndexed(answer.get("index"), endpoint);
            assertThat(answer.get("truncated").asBoolean()).as(endpoint).isFalse();
            assertThat(answer.has("emptyReasons")).as(endpoint).isFalse();
        }
    }

    @Test
    void anIndexThatIsRunningOrFailedAnswersNothingButItsState() {
        for (IndexStatus.State state : List.of(IndexStatus.State.INDEXING, IndexStatus.State.FAILED)) {
            CODE.force(sha("base"), state, 0, Map.of());

            JsonNode definition = ok("definition", "base", position(SERVICE, HELPER_CALL, 3));
            assertThat(definition.get("index").get("state").asString()).isEqualTo(state.name());
            assertThat(definition.has("symbol")).as(state.name()).isFalse();
            assertThat(ok("hover", "base", position(SERVICE, 26, 20)).has("hover"))
                    .isFalse();
            JsonNode references = ok("references", "base", position(SERVICE, HELPER_CALL, 3));
            assertThat(references.has("symbol")).isFalse();
            assertThat(references.get("references")).isEmpty();
            JsonNode callers = ok("callers", "base", "symbol=" + q(HELPER));
            assertThat(callers.get("sites")).as(state.name()).isEmpty();
            assertThat(callers.has("emptyReasons")).isFalse();
            assertThat(callers.has("declared")).isFalse();
            assertThat(ok("callees", "base", "symbol=" + q(RUN)).get("sites")).isEmpty();
            assertThat(ok("overrides", "base", "symbol=" + q(SERVICE_GO)).get("overrides"))
                    .isEmpty();
            assertThat(ok("entry-paths", "base", "symbol=" + q(RUN)).get("paths"))
                    .isEmpty();
            JsonNode diff = ok("graph-diff", "head", "base=" + sha("base").hex());
            assertThat(diff.get("baseIndex").get("state").asString()).isEqualTo(state.name());
            assertThat(strings(diff.get("notReady")))
                    .containsExactly(sha("base").hex());
        }
    }

    // ---------------------------------------------------------------- refusals

    @Test
    void refusesCommitsNoSyncedPrPinnedOnEveryEndpoint() {
        List<String> refused = List.of(
                sha("other").hex(), sha("head2").hex(), "abc", sha("head").hex().toUpperCase(java.util.Locale.ROOT));
        for (String commit : refused) {
            for (String template : OPERATIONS) {
                String uri = template.replace("{sha}", commit) + "?" + validQuery(template);
                Api.Response response = request(template, uri);
                assertThat(response.status()).as(uri).isEqualTo(404);
                assertThat(response.body()).as(uri).contains("Not a commit a synced PR pinned");
            }
        }
        // graph-diff reads its base as well
        for (String base : List.of(sha("other").hex(), sha("head2").hex(), "abc")) {
            assertThat(get("graph-diff", "head", "base=" + base).status())
                    .as(base)
                    .isEqualTo(404);
        }
    }

    @Test
    void refusesBadPositionsAndArguments() {
        for (String endpoint : List.of("definition", "hover", "references")) {
            for (String query : List.of(
                    position("../etc/passwd", 1, 1),
                    position("/etc/passwd", 1, 1),
                    position("src/../../x", 1, 1),
                    position(SERVICE, 0, 1),
                    position(SERVICE, 1, 0),
                    "path=" + SERVICE + "&line=x&col=1",
                    "path=" + SERVICE + "&line=1",
                    "line=1&col=1")) {
                Api.Response response = get(endpoint, "head", query);
                assertThat(response.status()).as(endpoint + "?" + query).isEqualTo(400);
                assertThat(response.contentType()).as(query).startsWith("application/problem+json");
            }
        }
        for (String query : List.of(
                "symbol=" + q("a b"),
                "symbol=" + q("a.B#" + "x".repeat(CodeIntelController.MAX_SYMBOL_LENGTH)),
                "symbol=" + q(HELPER) + "&depth=0",
                "symbol=" + q(HELPER) + "&depth=9",
                "symbol=" + q(HELPER) + "&depth=x",
                "depth=2")) {
            assertThat(get("callers", "head", query).status()).as(query).isEqualTo(400);
        }
        assertThat(get("callers", "head", "symbol=" + q(HELPER) + "&depth=8").status())
                .isEqualTo(200);
        assertThat(get("entry-paths", "head", "symbol=" + q(HELPER) + "&depth=12")
                        .status())
                .isEqualTo(200);
        assertThat(get("entry-paths", "head", "symbol=" + q(HELPER) + "&depth=13")
                        .status())
                .isEqualTo(400);
        assertThat(get("callees", "head", "symbol=").status()).isEqualTo(400);
        assertThat(get("graph-diff", "head", "").status()).isEqualTo(400);
        assertThat(get("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q("a b"))
                        .status())
                .isEqualTo(400);
    }

    @Test
    void theLongestSymbolIdIsAccepted() {
        String longest = "a.B#" + "x".repeat(CodeIntelController.MAX_SYMBOL_LENGTH - 4);
        assertThat(get("callers", "head", "symbol=" + q(longest)).status())
                .as("read, then unknown")
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------- wave M3 review (FIX-20)

    /** A local, a parameter or a keyword inside run() is not run() (APP4-5): IntelliJ would go to the local. */
    @Test
    void aPositionInABodyOffAnyNameOrUseNamesNothing() {
        JsonNode definition = ok("definition", "head", position(SERVICE, 4, 2));
        JsonNode hover = ok("hover", "head", position(SERVICE, 4, 2));
        JsonNode references = ok("references", "head", position(SERVICE, 4, 2));

        assertReady(definition.get("index"), "head");
        assertThat(definition.has("symbol")).as("never the enclosing run()").isFalse();
        assertThat(hover.has("hover")).isFalse();
        assertThat(references.has("symbol")).isFalse();
        assertThat(references.get("references")).isEmpty();
        assertThat(ok("definition", "head", position(SERVICE, 3, 2))
                        .get("symbol")
                        .get("id")
                        .asString())
                .as("on run()'s name")
                .isEqualTo(RUN);
    }

    /** Known means declared or used (APP4-3): a library method the index sees called is no 404. */
    @Test
    void aUsedButUndeclaredSymbolIsKnownOnEveryEndpoint() {
        for (String endpoint : List.of("callers", "callees", "overrides", "entry-paths")) {
            assertThat(get(endpoint, "head", "symbol=" + q(SIZE)).status())
                    .as(endpoint)
                    .isEqualTo(200);
        }
        JsonNode callees = ok("callees", "head", "symbol=" + q(SIZE));
        assertThat(callees.get("sites")).isEmpty();
        assertThat(callees.get("declared").asBoolean()).isFalse();
        assertThat(ok("overrides", "head", "symbol=" + q(SIZE)).get("overrides"))
                .isEmpty();
    }

    /** A graph diff of a symbol neither commit knows is a 404 like the other endpoints, not two empty lists (APP4-4). */
    @Test
    void aGraphDiffOfAnUnknownSymbolIsNotFound() {
        Api.Response unknown = get("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q("a.Nope#x()"));

        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.contentType()).startsWith("application/problem+json");
        assertThat(get("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q(SIZE))
                        .status())
                .as("used at both")
                .isEqualTo(200);
        assertThat(get("graph-diff", "head", "base=" + sha("base").hex() + "&symbol=" + q(OLD))
                        .status())
                .as("declared at base only")
                .isEqualTo(200);
        assertThat(get("graph-diff", "head", "base=" + sha("tip").hex() + "&symbol=" + q("a.Nope#x()"))
                        .status())
                .as("not indexed at base: the state says it, not a 404")
                .isEqualTo(200);
    }

    /**
     * The state, the search and the lookups of a request are one read (APP4-4): a prune landing between a state read
     * and the search would answer 404 "No symbol" instead of the state.
     */
    @Test
    void theIndexStateAndTheSearchAreOneRead() {
        CODE.prunedAroundSnapshots(sha("head"));

        JsonNode callers = ok("callers", "head", "symbol=" + q(HELPER));
        JsonNode paths = ok("entry-paths", "head", "symbol=" + q(HELPER));
        JsonNode diff = ok("graph-diff", "head", "base=" + sha("base").hex());

        assertReady(callers.get("index"), "head");
        assertThat(callers.get("sites")).isNotEmpty();
        assertReady(paths.get("index"), "head");
        assertReady(diff.get("index"), "head");
        assertThat(diff.get("notReady")).isEmpty();
        assertReady(ok("definition", "head", position(SERVICE, HELPER_CALL, 3)).get("index"), "head");
    }

    /** Until IDX-2 tests come from @Test annotations, as tests_for counts them, and the answer says so (APP4-2). */
    @Test
    void entryPathsReachAnnotatedTestsAndSayWhereTestsCameFrom() {
        JsonNode answer = ok("entry-paths", "head", "symbol=" + q(DOCUMENTED));

        assertThat(answer.get("paths")).hasSize(1);
        JsonNode test = answer.get("paths").get(0).get("entryPoint");
        assertThat(test.get("kind").asString()).isEqualTo("TEST");
        assertThat(test.get("symbol").asString()).isEqualTo(CodeFixture.TEST_DOCUMENTS);
        assertThat(test.get("displayName").asString()).isEqualTo("Test ServiceTest#documents");
        assertThat(answer.get("testsFrom").asString()).isEqualTo("TEST_ANNOTATIONS");
        assertThat(strings(answer.get("entryPointKinds"))).containsExactly("MAIN", "REST");
        assertThat(answer.has("coverageNotes")).as("REST is recorded too").isFalse();
    }

    /**
     * Wave M3b review, N20-8: over an index that records only {@code main}, as every index until IDX-2, the answer says
     * what its entry points leave out. Nothing pinned this note.
     */
    @Test
    void entryPathsOverAnIndexOfMainOnlySayWhatTheEntryPointsLeaveOut() {
        CodeFixture.StatusOverride.ONLY_MAIN.set(true);
        // A status of its own, so the entry points cached for the status as it was are read again
        CODE.force(sha("head"), IndexStatus.State.READY, 0.987654, Map.of());

        JsonNode found = ok("entry-paths", "head", "symbol=" + q(CodeFixture.deep(0)));
        JsonNode none = ok("entry-paths", "head", "symbol=" + q(CodeFixture.LONELY));

        assertThat(strings(found.get("entryPointKinds"))).containsExactly("MAIN");
        assertThat(found.get("paths")).isNotEmpty();
        assertThat(strings(found.get("coverageNotes")))
                .anySatisfy(n -> assertThat(n).startsWith("Entry points: the index at this commit records only main"))
                .anySatisfy(n -> assertThat(n).startsWith("Tests: methods annotated @Test"));
        // Said once, in coverageNotes: the reasons for an empty answer do not repeat the notes (FIX-23)
        assertThat(strings(none.get("coverageNotes")))
                .anySatisfy(n -> assertThat(n).startsWith("Entry points: the index at this commit records only main"));
        assertThat(strings(none.get("emptyReasons")))
                .isNotEmpty()
                .noneSatisfy(n -> assertThat(n).startsWith("Entry points: the index at this commit records only main"))
                .noneSatisfy(n -> assertThat(n).startsWith("Tests: methods annotated @Test"));
    }

    @Test
    void theIndexStateNamesTheSkippedFilesSoAFullListCanBeFlagged() {
        CODE.forceSkipped(sha("head"), 3);

        JsonNode callers = ok("callers", "head", "symbol=" + q(CodeFixture.HOT));

        assertThat(callers.get("sites")).isNotEmpty();
        assertThat(callers.get("index").get("skippedUnits").asInt()).isEqualTo(3);
        assertThat(ok("callers", "base", "symbol=" + q(CodeFixture.HOT))
                        .get("index")
                        .get("skippedUnits")
                        .asInt())
                .isZero();
    }

    /** The file says whether its commit is indexed, so the editor's notice works on the app, not only the mock (UI4-1). */
    @Test
    void aFileCarriesItsCommitsIndexState() {
        JsonNode file = ok("file", "head", "path=" + q(SERVICE));
        JsonNode tip = ok("file", "tip", "path=" + q(SERVICE));

        assertReady(file.get("index"), "head");
        assertThat(file.get("indexed").asBoolean()).isTrue();
        assertThat(tip.get("index").get("state").asString()).isEqualTo("NOT_INDEXED");
        assertThat(tip.get("indexed").asBoolean()).isFalse();
        CODE.force(sha("head"), IndexStatus.State.INDEXING, 0, Map.of());
        assertThat(ok("file", "head", "path=" + q(SERVICE))
                        .get("index")
                        .get("state")
                        .asString())
                .isEqualTo("INDEXING");
    }

    /**
     * An index whose read connections all stay busy answers 503 on every code endpoint, with a code and a retry, never
     * an empty list and never the 500 a 30 second wait used to end in (APP4-1).
     */
    @Test
    void aBusyIndexIsA503ThatSaysTryAgain() {
        CODE.busy = true;
        for (String template : OPERATIONS) {
            String endpoint = template.substring(template.lastIndexOf('/') + 1);
            Api.Response response = get(endpoint, "head", validQuery(template));

            assertThat(response.status()).as(endpoint).isEqualTo(503);
            assertThat(response.contentType()).as(endpoint).startsWith("application/problem+json");
            assertThat(response.json().get("code").asString()).as(endpoint).isEqualTo("INDEX_BUSY");
        }
        MockHttpServletResponse raw = mvc.get()
                .uri(URI.create("/api/code/" + sha("head").hex() + "/callers?symbol=" + q(HELPER)))
                .header("Host", "127.0.0.1:7779")
                .exchange()
                .getResponse();
        assertThat(raw.getHeader("Retry-After")).isEqualTo("1");
    }

    /**
     * Wave M3b review, NX-1: git serves the file whatever the index does, so a busy index never costs the editor its
     * file. The index state is {@code UNKNOWN} then, which says to ask again, not that the commit is not indexed.
     */
    @Test
    void aFileIsServedWhileTheIndexIsBusyWithItsStateUnknown() {
        CODE.busy = true;

        JsonNode file = ok("file", "head", "path=" + q(SERVICE));

        assertThat(file.get("content").asString()).contains("service line 1");
        assertThat(file.get("index").get("state").asString()).isEqualTo("UNKNOWN");
        assertThat(file.get("index").get("commit").asString())
                .isEqualTo(sha("head").hex());
        assertThat(file.get("index").has("files")).isFalse();
        assertThat(file.get("indexed").asBoolean()).isFalse();
    }

    /**
     * Wave UXa review, F22 smaller: {@code /file} forgave only a busy index, so any other failure to read the index
     * state (an unreadable {@code index.db}) was a 500 for a file git could serve.
     */
    @Test
    void aFileIsServedWhenTheIndexStateCannotBeReadAtAll() {
        CODE.broken = new org.springframework.dao.DataAccessResourceFailureException("unable to open index.db");

        JsonNode file = ok("file", "head", "path=" + q(SERVICE));

        assertThat(file.get("content").asString()).contains("service line 1");
        assertThat(file.get("index").get("state").asString()).isEqualTo("UNKNOWN");
    }

    // ---------------------------------------------------------------- helpers

    private static String validQuery(String template) {
        if (template.endsWith("/definition") || template.endsWith("/hover") || template.endsWith("/references")) {
            return position(SERVICE, HELPER_CALL, 3);
        }
        if (template.endsWith("/graph-diff")) {
            return "base=" + sha("base").hex();
        }
        return "symbol=" + q(HELPER);
    }

    private List<String> callers(String symbol, String extra) {
        List<String> found = new ArrayList<>();
        ok("callers", "head", "symbol=" + q(symbol) + extra)
                .get("sites")
                .forEach(s -> found.add(
                        s.get("caller").asString() + "@" + s.get("depth").asInt()));
        return found;
    }

    private static List<String> edges(JsonNode edges) {
        List<String> out = new ArrayList<>();
        edges.forEach(e -> out.add(e.get("from").asString() + ">" + e.get("to").asString() + ":"
                + e.get("kind").asString()));
        return out;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    private static void assertReady(JsonNode index, String commit) {
        assertThat(index.get("state").asString()).isEqualTo("READY");
        assertThat(index.get("commit").asString()).isEqualTo(sha(commit).hex());
    }

    private static void assertNotIndexed(JsonNode index, String endpoint) {
        assertThat(index.get("state").asString()).as(endpoint).isEqualTo("NOT_INDEXED");
        assertThat(index.get("commit").asString())
                .as(endpoint)
                .isEqualTo(sha("tip").hex());
        assertThat(index.has("files")).as(endpoint).isFalse();
        assertThat(index.has("resolutionRate")).as(endpoint).isFalse();
    }

    private static String position(String path, int line, int col) {
        return "path=" + path + "&line=" + line + "&col=" + col;
    }

    private static String q(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Api.Response get(String endpoint, String commit, String query) {
        return request("/api/code/{sha}/" + endpoint, "/api/code/" + sha(commit).hex() + "/" + endpoint + "?" + query);
    }

    /**
     * As {@link Api#get}, but the query is sent as already encoded: a symbol id holds {@code #} and parentheses, which
     * a URI template would encode a second time.
     */
    private Api.Response request(String template, String uri) {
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
        contract.assertValid("GET", template, response.getStatus(), response.getContentType(), body);
        return new Api.Response(response.getStatus(), response.getContentType(), body);
    }

    private JsonNode ok(String endpoint, String commit, String query) {
        Api.Response response = get(endpoint, commit, query);
        assertThat(response.status())
                .as(endpoint + "?" + query + " " + response.body())
                .isEqualTo(200);
        return response.json();
    }
}
