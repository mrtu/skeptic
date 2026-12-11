package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DESIGN §10's flag rules, each passing and failing. */
class FlagValidatorTest {
    @TempDir
    Path tempDir;

    private ProposalWorld world;

    @BeforeEach
    void setUp() {
        world = new ProposalWorld(tempDir);
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    static String flag(String symbol, String note) {
        return "{\"module\": \"svc\", \"symbol\": \"" + symbol + "\", \"note\": \"" + note + "\"}";
    }

    private Validation validate(String payload) {
        return world.validate(ProposalKind.FLAG, "svc", payload);
    }

    @Test
    void evidenceInTheModuleOnAJoinedEntryIsOkWithTheContractShown() {
        Validation v = validate(flag(ProposalWorld.SAVE, "Writes before checking, OrderService.java:4."));

        assertThat(v.ok()).isTrue();
        assertThat(v.shown())
                .containsEntry("entry", "OrderService.save")
                .containsEntry("contract", "Saves the order through the DAO.")
                .containsEntry("evidence", "/svc/OrderService.java:4")
                .containsEntry("evidenceText", "    dao.save(o);");
        assertThat(v.normalized().orElseThrow())
                .contains("\"entry\":\"OrderService.save\"")
                .contains("\"note\":\"Writes before checking, OrderService.java:4.\"");
    }

    @Test
    void aRepositoryPathWithASlashIsTakenAsItIs() {
        Validation v = validate(flag(ProposalWorld.SAVE, "Writes first, /svc/OrderService.java:3-4"));

        assertThat(v.ok()).isTrue();
        assertThat(v.shown()).containsEntry("evidence", "/svc/OrderService.java:3-4");
    }

    @Test
    void aRepositoryPathWithoutASlashIsTriedBeforeTheScope() {
        Validation v = validate(flag(ProposalWorld.SAVE, "Writes first, svc/OrderService.java:4"));

        assertThat(v.ok()).isTrue();
        assertThat(v.shown()).containsEntry("evidence", "/svc/OrderService.java:4");
    }

    @Test
    void aNoteWithoutEvidenceIsRejected() {
        assertThat(validate(flag(ProposalWorld.SAVE, "Writes before checking.")).problems())
                .singleElement()
                .asString()
                .contains("cites no file:line");
    }

    @Test
    void evidenceMissingAtTheOverlayCommitIsRejected() {
        assertThat(validate(flag(ProposalWorld.SAVE, "New, New.java:1")).problems())
                .singleElement()
                .asString()
                .contains("does not exist at the overlay commit");
    }

    @Test
    void evidencePastTheEndOfTheFileIsRejected() {
        assertThat(validate(flag(ProposalWorld.SAVE, "Far, OrderService.java:11"))
                        .problems())
                .singleElement()
                .asString()
                .contains("past the end");
    }

    @Test
    void evidenceOutsideTheModuleIsRejected() {
        assertThat(validate(flag(ProposalWorld.SAVE, "Posted, /web/Api.java:4")).problems())
                .singleElement()
                .asString()
                .contains("belongs to the overlay module \"web\"");
    }

    @Test
    void aSymbolNoEntryOfTheModuleDescribesIsRejected() {
        assertThat(validate(flag(ProposalWorld.CHARGE, "Charges, OrderService.java:8"))
                        .problems())
                .singleElement()
                .asString()
                .contains("no entry of the overlay module");
    }

    @Test
    void aSymbolNotInTheIndexIsRejected() {
        assertThat(validate(flag("svc.OrderService#gone()", "Gone, OrderService.java:4"))
                        .problems())
                .singleElement()
                .asString()
                .contains("is not in the index");
    }

    @Test
    void aMalformedSymbolIdIsRejected() {
        assertThat(validate(flag("not an id", "x, OrderService.java:4")).problems())
                .singleElement()
                .asString()
                .contains("is not a symbol id");
    }

    @Test
    void theSameFlagAgainIsAConflictUntilReplaced() {
        String payload = flag(ProposalWorld.SAVE, "skips   validation, OrderService.java:4");

        assertThat(validate(payload).conflicts()).singleElement().satisfies(c -> {
            assertThat(c.what()).contains("OrderService.save");
            assertThat(c.replaced()).isFalse();
        });
        assertThat(validate(payload).ok()).isFalse();
        assertThat(world.validate(ProposalKind.FLAG, "svc", payload, true).ok()).isTrue();
    }

    @Test
    void withoutAnIndexTheEntryCheckIsNotRun() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("bare"), false)) {
            Validation v = bare.validate(
                    ProposalKind.FLAG, "svc", flag(ProposalWorld.SAVE, "Writes first, OrderService.java:4"));

            assertThat(v.problems()).isEmpty();
            assertThat(v.outcome()).isEqualTo(Validation.Outcome.INCOMPLETE);
            assertThat(v.normalized()).isEmpty();
            assertThat(v.shown()).containsEntry("evidence", "/svc/OrderService.java:4");
        }
    }

    @Test
    void theNoteIsAtMost2000Characters() {
        String pad = "x".repeat(2_000 - " OrderService.java:4".length());

        assertThat(validate(flag(ProposalWorld.SAVE, pad + " OrderService.java:4"))
                        .ok())
                .isTrue();
        assertThat(validate(flag(ProposalWorld.SAVE, pad + "x OrderService.java:4"))
                        .problems())
                .singleElement()
                .asString()
                .contains("over the limit of 2000");
    }

    @Test
    void evidenceTokensAreFoundAmongWordsAndPunctuation() {
        assertThat(FlagValidator.evidence("see (a/B.java:12-14), then"))
                .contains(new FlagValidator.Token("a/B.java", LineRange.of(12, 14)));
        assertThat(FlagValidator.evidence("line /a/B.java:3."))
                .contains(new FlagValidator.Token("/a/B.java", LineRange.line(3)));
        assertThat(FlagValidator.evidence("a/B.java:0 and B.java:5-4 and B.java"))
                .isEmpty();
    }
}
