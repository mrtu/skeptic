package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.code.CodeFixture.CODE;
import static dev.joao.skeptic.app.api.code.CodeFixture.DOCUMENTED;
import static dev.joao.skeptic.app.api.code.CodeFixture.HELPER;
import static dev.joao.skeptic.app.api.code.CodeFixture.HELPER_CALL;
import static dev.joao.skeptic.app.api.code.CodeFixture.SIZE_CALL;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code Symbol.overlay} on definition and hover answers: the overlay's notes on the symbol at the viewed commit, at
 * most 20, each cut at 1,000 characters, absent when the overlay can't be read. Over {@link CodeFixture}'s index and
 * an {@code OverlayQuery} the test sets, every answer checked against the contract.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, CodeFixture.Beans.class, SymbolOverlayApiTest.Overlay.class})
class SymbolOverlayApiTest {

    /** The overlay the context reads: the notes it answers, or a failure, and every question asked. */
    static final AtomicReference<List<OverlayNote>> NOTES = new AtomicReference<>(List.of());

    static final AtomicReference<Optional<RuntimeException>> FAILURE = new AtomicReference<>(Optional.empty());

    static final List<String> ASKED = new CopyOnWriteArrayList<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class Overlay {
        @Bean
        OverlayQuery testOverlay() {
            return new OverlayQuery() {
                @Override
                public Optional<CommitSha> overlayCommit() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> moduleOf(RepoPath path) {
                    return Optional.empty();
                }

                @Override
                public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                    ASKED.add(symbol.value() + "@" + viewed.hex());
                    FAILURE.get().ifPresent(e -> {
                        throw e;
                    });
                    return NOTES.get();
                }

                @Override
                public List<OverlayNote> forModule(String module, CommitSha viewed) {
                    return List.of();
                }
            };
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
        snapshots.save(snapshot(7601, "head", Instant.parse("2026-12-01T10:00:00Z")));
        CODE.reset();
        NOTES.set(List.of());
        FAILURE.set(Optional.empty());
        ASKED.clear();
    }

    @AfterEach
    void tearDown() {
        CODE.reset();
    }

    private static OverlayNote note(String kind, String text, boolean stale, boolean byName) {
        return new OverlayNote(
                "svc", kind, Optional.of(SymbolId.of(HELPER)), Optional.of(RepoPath.of(SERVICE)), text, stale, byName);
    }

    @Test
    void definitionCarriesTheOverlaysNotesAtTheViewedCommit() {
        NOTES.set(List.of(
                note("contract", "  Returns the helper's answer. " + HOSTILE + "  ", false, false),
                note("flag", "Skips the cache, Service.java:14", true, true)));

        JsonNode symbol = definition().get("symbol");

        assertThat(ASKED).containsExactly(HELPER + "@" + sha("head").hex());
        JsonNode overlay = symbol.get("overlay");
        assertThat(overlay).hasSize(2);
        JsonNode contract = overlay.get(0);
        assertThat(contract.get("module").asString()).isEqualTo("svc");
        assertThat(contract.get("kind").asString()).isEqualTo("contract");
        assertThat(contract.get("symbol").asString()).isEqualTo(HELPER);
        assertThat(contract.get("path").asString()).isEqualTo(SERVICE);
        assertThat(contract.get("text").asString())
                .as("trimmed, untrusted text passed as text")
                .isEqualTo(("Returns the helper's answer. " + HOSTILE).strip());
        assertThat(contract.get("stale").asBoolean()).isFalse();
        assertThat(contract.get("byName").asBoolean()).isFalse();
        JsonNode flag = overlay.get(1);
        assertThat(flag.get("stale").asBoolean()).isTrue();
        assertThat(flag.get("byName").asBoolean()).isTrue();
    }

    @Test
    void hoverCarriesThemToo() {
        NOTES.set(List.of(note("logic", "Delegates.", false, false)));

        JsonNode hover = ok("hover", "path=" + SERVICE + "&line=26&col=20").get("hover");

        assertThat(hover.get("symbol").get("id").asString()).isEqualTo(DOCUMENTED);
        assertThat(hover.get("symbol").get("overlay").get(0).get("text").asString())
                .isEqualTo("Delegates.");
        assertThat(ASKED).containsExactly(DOCUMENTED + "@" + sha("head").hex());
    }

    @Test
    void notesAreTrimmedToTwentyOfAThousandCharactersEach() {
        List<OverlayNote> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            many.add(note("flag", i + " " + "x".repeat(1_500), false, false));
        }
        NOTES.set(many);

        JsonNode overlay = definition().get("symbol").get("overlay");

        assertThat(overlay).hasSize(20);
        String text = overlay.get(0).get("text").asString();
        assertThat(text.codePointCount(0, text.length())).isEqualTo(1_001);
        assertThat(text).startsWith("0 xxx").endsWith("x…");
        assertThat(overlay.get(19).get("text").asString()).startsWith("19 ");
        NOTES.set(List.of(note("flag", "y".repeat(1_000), false, false)));
        assertThat(definition().get("symbol").get("overlay").get(0).get("text").asString())
                .as("a note of exactly the limit is not cut")
                .isEqualTo("y".repeat(1_000));
    }

    @Test
    void anEmptyOverlayIsAnEmptyListAndAFailingOneLeavesItOut() {
        assertThat(definition().get("symbol").get("overlay")).isEmpty();

        FAILURE.set(Optional.of(new IllegalStateException("checkout gone")));
        JsonNode symbol = definition().get("symbol");
        assertThat(symbol.get("id").asString()).isEqualTo(HELPER);
        assertThat(symbol.has("overlay")).as("the definition still answers").isFalse();
        assertThat(ok("hover", "path=" + SERVICE + "&line=26&col=20")
                        .get("hover")
                        .get("symbol")
                        .has("overlay"))
                .isFalse();
    }

    @Test
    void noSymbolNoQuestion() {
        JsonNode library = ok("definition", "path=" + SERVICE + "&line=" + SIZE_CALL + "&col=6");
        assertThat(library.has("symbol")).isFalse();
        assertThat(ASKED).isEmpty();
    }

    private JsonNode definition() {
        return ok("definition", "path=" + SERVICE + "&line=" + HELPER_CALL + "&col=3");
    }

    private JsonNode ok(String endpoint, String query) {
        Api.Response response = api.get(
                "/api/code/{sha}/" + endpoint, "/api/code/" + sha("head").hex() + "/" + endpoint + "?" + query);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }
}
