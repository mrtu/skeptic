package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DESIGN §10's finding rules, each passing and failing. */
class FindingValidatorTest {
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

    /** A finding in {@code svc} citing {@code svc/OrderService.java} at {@code line} on {@code side}. */
    static String finding(String summary, String path, int line, String side) {
        return """
                {"module": "svc", "kind": "bug", "severity": "medium", "summary": "%s",
                 "evidence": [{"path": "%s", "line": %d, "side": "%s"}]}
                """.formatted(summary, path, line, side);
    }

    private Validation validate(String payload) {
        return world.validate(ProposalKind.FINDING, "svc", payload);
    }

    @Test
    void aPreExistingDefectIsOkWithItsEvidenceInOverlayNumbering() {
        Validation v = validate(finding("Saves without a transaction.", ProposalWorld.SERVICE_FILE, 6, "BASE"));

        assertThat(v.problems()).isEmpty();
        assertThat(v.ok()).isTrue();
        assertThat(v.checkedAt()).contains(world.overlay);
        assertThat(v.normalized().orElseThrow())
                .contains("\"evidence\":[\"/svc/OrderService.java:4\"]")
                .contains("\"symbols\":[\"" + ProposalWorld.SAVE + "\"]")
                .contains("\"kind\":\"bug\"");
    }

    @Test
    void evidenceWhoseTextDiffersAtTheOverlayCommitIsRejected() {
        Validation v = validate(finding("Overflows.", ProposalWorld.SERVICE_FILE, 9, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("changed or are gone at the overlay commit");
    }

    @Test
    void evidenceMissingAtTheBaseIsRejected() {
        Validation v = validate(finding("New code.", "svc/New.java", 1, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("does not exist at the PR base");
    }

    @Test
    void evidencePastTheEndOfTheFileIsRejected() {
        Validation v = validate(finding("Too far.", ProposalWorld.SERVICE_FILE, 40, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("past the end");
    }

    @Test
    void headEvidenceOnLinesThePrDidNotChangeIsCarriedThroughTheBase() {
        Validation v = validate(finding("Saves without a transaction.", ProposalWorld.SERVICE_FILE, 6, "HEAD"));

        assertThat(v.ok()).isTrue();
        assertThat(v.normalized().orElseThrow()).contains("/svc/OrderService.java:4");
    }

    @Test
    void headEvidenceOnCodeThePrChangedIsNotPreExisting() {
        Validation v = validate(finding("Pays twice.", ProposalWorld.SERVICE_FILE, 10, "HEAD"));

        assertThat(v.problems()).singleElement().asString().contains("not pre-existing");
    }

    @Test
    void introducedMustBePreExisting() {
        String ok = finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE")
                .replace("{\"module\"", "{\"introduced\": \"pre-existing\", \"module\"");
        String bad = ok.replace("pre-existing", "this-pr");

        assertThat(validate(ok).ok()).isTrue();
        assertThat(validate(bad).problems()).singleElement().asString().contains("introduced");
    }

    @Test
    void theSummaryIsAtMost300Characters() {
        String at = "a".repeat(300);

        assertThat(validate(finding(at, ProposalWorld.SERVICE_FILE, 6, "BASE")).ok())
                .isTrue();
        assertThat(validate(finding(at + "b", ProposalWorld.SERVICE_FILE, 6, "BASE"))
                        .problems())
                .singleElement()
                .asString()
                .contains("over the limit of 300");
    }

    @Test
    void theKindIsOneOfTheOverlaysEight() {
        String payload = finding("Slow.", ProposalWorld.SERVICE_FILE, 6, "BASE");

        assertThat(validate(payload.replace("\"bug\"", "\"perf\"")).ok()).isTrue();
        assertThat(validate(payload.replace("\"bug\"", "\"performance\"")).problems())
                .singleElement()
                .asString()
                .contains("kind");
    }

    @Test
    void theSeverityIsHighMediumOrLow() {
        String payload = finding("Slow.", ProposalWorld.SERVICE_FILE, 6, "BASE");

        assertThat(validate(payload.replace("\"medium\"", "\"critical\"")).problems())
                .singleElement()
                .asString()
                .contains("severity");
    }

    @Test
    void evidenceOutsideTheModuleIsRejected() {
        Validation v = validate(finding("Wrong place.", ProposalWorld.API_FILE, 4, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("belongs to the overlay module \"web\"");
    }

    @Test
    void aPathThatLeavesTheRepositoryIsRejected() {
        Validation v = validate(finding("Escape.", "../etc/passwd", 1, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("not a repository path");
    }

    @Test
    void anUnknownFieldIsRejected() {
        String payload = finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE")
                .replace("{\"module\"", "{\"status\": \"confirmed\", \"module\"");

        assertThat(validate(payload).problems()).singleElement().asString().contains("unknown field \"status\"");
    }

    @Test
    void aDuplicateOfAnOpenOverlayFindingOnTheSameSymbolIsRejected() {
        // Base line 10 is overlay line 8, in charge, where F-abc123 already is
        Validation v = validate(finding("Charges without a lock.", ProposalWorld.SERVICE_FILE, 10, "BASE"));

        assertThat(v.problems())
                .singleElement()
                .asString()
                .contains("duplicates the open overlay finding \"F-abc123\"");
    }

    @Test
    void aClosedOverlayFindingOnTheSymbolIsNoDuplicate() {
        world.write("svc/.ai/findings.json", """
                {"findings": [{"id": "F-abc123", "status": "fixed", "summary": "Charges without a lock.",
                  "sourceHash": "%s", "evidence": ["OrderService.java:8"]}]}
                """.formatted(world.overlay.hex()));

        Validation v = validate(finding("Charges without a lock.", ProposalWorld.SERVICE_FILE, 10, "BASE"));

        assertThat(v.ok()).isTrue();
    }

    @Test
    void anOverlayFindingWhoseEvidenceMovedSinceItsCommitIsNoDuplicate() {
        // Written at the base, where OrderService.java differs from the overlay commit: its line 8 means nothing here
        world.write("svc/.ai/findings.json", """
                {"findings": [{"id": "F-abc123", "status": "reported", "summary": "Charges without a lock.",
                  "sourceHash": "%s", "evidence": ["OrderService.java:8"]}]}
                """.formatted(world.base.hex()));

        Validation v = validate(finding("Charges without a lock.", ProposalWorld.SERVICE_FILE, 10, "BASE"));

        assertThat(v.ok()).isTrue();
    }

    @Test
    void anOverlayFindingInAnotherModuleOnTheSymbolIsADuplicate() {
        world.write("web/.ai/findings.json", """
                {"findings": [{"id": "F-def456", "status": "confirmed", "summary": "Saves twice.",
                  "sourceHash": "%s", "evidence": ["/svc/OrderService.java:4"]}]}
                """.formatted(world.overlay.hex()));

        Validation v = validate(finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE"));

        assertThat(v.problems()).singleElement().asString().contains("\"F-def456\" in \"web\" on OrderService#save");
    }

    @Test
    void withoutAnIndexTheDuplicateCheckIsNotRun() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("bare"), false)) {
            Validation v = bare.validate(
                    ProposalKind.FINDING, "svc", finding("Charges.", ProposalWorld.SERVICE_FILE, 10, "BASE"));

            assertThat(v.problems()).isEmpty();
            assertThat(v.outcome()).isEqualTo(Validation.Outcome.INCOMPLETE);
            assertThat(v.notRun()).singleElement().asString().contains("is not indexed");
        }
    }

    @Test
    void anUnreadableCheckoutHeadRunsNoOverlayCheck() {
        world.head.set(java.util.Optional.empty());

        Validation v = validate(finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE"));

        assertThat(v.outcome()).isEqualTo(Validation.Outcome.INCOMPLETE);
        assertThat(v.notRun()).singleElement().asString().contains("head can't be read");
        assertThat(v.normalized()).isEmpty();
    }

    @Test
    void anOverlayCommitMissingFromTheCloneRunsNoOverlayCheck() {
        world.head.set(java.util.Optional.of(dev.joao.skeptic.core.model.CommitSha.of("1".repeat(40))));

        Validation v = validate(finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE"));

        assertThat(v.notRun()).singleElement().asString().contains("not in Skeptic's clone");
    }

    @Test
    void atMostTenEvidenceItems() {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            items.append(i == 0 ? "" : ",").append("{\"path\": \"svc/OrderService.java\", \"line\": 6}");
        }
        String payload = """
                {"module": "svc", "kind": "bug", "severity": "low", "summary": "Many.", "evidence": [%s]}
                """.formatted(items);

        assertThat(validate(payload).problems()).singleElement().asString().contains("has 11 items");
    }
}
