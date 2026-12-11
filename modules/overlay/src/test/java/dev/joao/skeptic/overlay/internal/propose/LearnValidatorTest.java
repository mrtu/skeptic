package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DESIGN §10's learn rules, each passing and failing. */
class LearnValidatorTest {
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

    static String learn(String question, String... files) {
        return "{\"module\": \"svc\", \"question\": \"" + question + "\", \"files\": [\"" + String.join("\", \"", files)
                + "\"]}";
    }

    private Validation validate(String payload) {
        return world.validate(ProposalKind.LEARN, "svc", payload);
    }

    @Test
    void filesInTheModuleAtTheOverlayCommitAreOk() {
        Validation v = validate(learn("how is an order charged?", ProposalWorld.SERVICE_FILE, "svc/OrderDao.java"));

        assertThat(v.ok()).isTrue();
        assertThat(v.normalized().orElseThrow())
                .isEqualTo("{\"module\":\"svc\",\"question\":\"how is an order charged?\",\"files\":"
                        + "[\"/svc/OrderService.java\",\"/svc/OrderDao.java\"]}");
    }

    @Test
    void aFileMissingAtTheOverlayCommitIsRejected() {
        Validation v = validate(learn("what is new?", "svc/New.java"));

        assertThat(v.problems()).singleElement().asString().contains("does not exist at the overlay commit");
    }

    @Test
    void aFileOfAnotherModuleIsRejected() {
        Validation v = validate(learn("how is an order posted?", ProposalWorld.API_FILE));

        assertThat(v.problems()).singleElement().asString().contains("belongs to the overlay module \"web\"");
    }

    @Test
    void theModuleIsTheLongestScopePrefixNotAnyPrefix() {
        // svc/OrderService.java is under the root module's empty scope too, but svc's is longer
        Validation v = world.validate(
                ProposalKind.LEARN,
                ".",
                learn("how is an order charged?", ProposalWorld.SERVICE_FILE).replace("\"svc\"", "\".\""));

        assertThat(v.problems()).singleElement().asString().contains("belongs to the overlay module \"svc\"");
    }

    @Test
    void aRepeatedFileIsRejected() {
        Validation v = validate(learn("twice?", ProposalWorld.SERVICE_FILE, ProposalWorld.SERVICE_FILE));

        assertThat(v.problems()).singleElement().asString().contains("repeats");
    }

    @Test
    void anExistingQuestionIsAConflictUntilReplaced() {
        String payload = learn("How is an order saved", ProposalWorld.SERVICE_FILE);

        Validation conflicting = validate(payload);
        Validation replaced = world.validate(ProposalKind.LEARN, "svc", payload, true);

        assertThat(conflicting.problems()).isEmpty();
        assertThat(conflicting.outcome()).isEqualTo(Validation.Outcome.FAILED);
        assertThat(conflicting.conflicts())
                .singleElement()
                .satisfies(c -> assertThat(c.existing()).contains("OrderService.java"));
        assertThat(replaced.ok()).isTrue();
    }

    @Test
    void theQuestionIsAtMost500Characters() {
        assertThat(validate(learn("q".repeat(500), ProposalWorld.SERVICE_FILE)).ok())
                .isTrue();
        assertThat(validate(learn("q".repeat(501), ProposalWorld.SERVICE_FILE)).problems())
                .singleElement()
                .asString()
                .contains("over the limit of 500");
    }

    @Test
    void aQuestionThatCouldBeAnOptionIsRejected() {
        assertThat(validate(learn("--repo x", ProposalWorld.SERVICE_FILE)).problems())
                .singleElement()
                .asString()
                .contains("starts with '-'");
    }

    @Test
    void aFileThatCouldBeAnOptionIsRejected() {
        assertThat(validate(learn("q?", "-rf")).problems())
                .singleElement()
                .asString()
                .contains("starts with '-'");
    }

    @Test
    void atMostTenFiles() {
        String[] files = new String[11];
        java.util.Arrays.fill(files, ProposalWorld.SERVICE_FILE);

        assertThat(validate(learn("q?", files)).problems())
                .singleElement()
                .asString()
                .contains("has 11 items");
    }

    @Test
    void anUnknownModuleIsRejected() {
        Validation v = world.validate(
                ProposalKind.LEARN,
                "nope",
                learn("q?", ProposalWorld.SERVICE_FILE).replace("\"svc\"", "\"nope\""));

        assertThat(v.problems()).singleElement().asString().contains("is not an overlay module");
    }

    @Test
    void aPayloadNamingAnotherModuleThanTheProposalIsRejected() {
        Validation v = world.validate(ProposalKind.LEARN, "web", learn("q?", ProposalWorld.SERVICE_FILE));

        assertThat(v.problems()).singleElement().asString().contains("is not the proposal's module");
    }

    @Test
    void aPayloadThatIsNotAnObjectIsRejected() {
        assertThat(validate("[1, 2]").problems()).singleElement().asString().contains("not a JSON object");
        assertThat(validate("{not json").problems()).singleElement().asString().contains("not a JSON object");
    }
}
