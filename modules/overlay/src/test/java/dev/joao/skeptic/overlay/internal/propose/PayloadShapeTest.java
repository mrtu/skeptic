package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Validation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Untrusted payloads of the wrong shape: every field's type, presence and bounds, and files that can't be read. */
class PayloadShapeTest {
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

    private Validation finding(String payload) {
        return world.validate(ProposalKind.FINDING, "svc", payload);
    }

    private Validation flow(String payload) {
        return world.validate(ProposalKind.FLOW, "web", payload);
    }

    private static final String OK_FINDING =
            FindingValidatorTest.finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE");

    @Test
    void anOversizedOrDeeplyNestedPayloadIsRejectedUnread() {
        String huge = OK_FINDING.replace("\"Saves.\"", "\"" + "s".repeat(Json.MAX_PAYLOAD_CHARS) + "\"");
        String deep = OK_FINDING.replace("\"Saves.\"", "[".repeat(40) + "]".repeat(40));

        assertThat(finding(huge).problems()).singleElement().asString().contains("not a JSON object");
        assertThat(finding(deep).problems()).singleElement().asString().contains("not a JSON object");
    }

    @Test
    void aTextThatIsNotAStringIsRejected() {
        assertThat(finding(OK_FINDING.replace("\"Saves.\"", "42")).problems())
                .singleElement()
                .asString()
                .isEqualTo("summary must be a string");
    }

    @Test
    void aMissingRequiredFieldIsRejected() {
        assertThat(finding(OK_FINDING.replace("\"severity\": \"medium\",", "")).problems())
                .singleElement()
                .asString()
                .isEqualTo("severity is missing");
    }

    @Test
    void aLineMustBeAWholeNumberOfAtLeastOne() {
        for (String line : new String[] {"0", "-3", "1.5", "\"6\"", "99999999999"}) {
            assertThat(finding(OK_FINDING.replace("\"line\": 6", "\"line\": " + line))
                            .problems())
                    .as(line)
                    .singleElement()
                    .asString()
                    .contains("must be a line number of at least 1");
        }
        assertThat(finding(OK_FINDING.replace("\"line\": 6, ", "")).problems())
                .singleElement()
                .asString()
                .isEqualTo("evidence 1: line is missing");
    }

    @Test
    void anArrayThatIsNotOneIsRejected() {
        String payload = OK_FINDING.replaceAll("\"evidence\": \\[.*]", "\"evidence\": \"svc/OrderService.java:6\"");

        assertThat(finding(payload).problems()).singleElement().asString().isEqualTo("evidence must be an array");
    }

    @Test
    void anEvidenceItemMustBeAnObject() {
        String payload = OK_FINDING.replaceAll("\"evidence\": \\[.*]", "\"evidence\": [\"svc/OrderService.java:6\"]");

        assertThat(finding(payload).problems()).singleElement().asString().contains("must be an object");
    }

    @Test
    void evidenceSideAndNoteAreChecked() {
        assertThat(finding(OK_FINDING.replace("\"BASE\"", "\"MERGE\"")).problems())
                .singleElement()
                .asString()
                .contains("side");
        String noted = OK_FINDING.replace("\"side\"", "\"note\": \"%s\", \"side\"");
        assertThat(finding(noted.formatted("n".repeat(500))).ok()).isTrue();
        assertThat(finding(noted.formatted("n".repeat(501))).problems())
                .singleElement()
                .asString()
                .contains("note is 501 characters");
    }

    @Test
    void anUnknownEvidenceFieldIsRejected() {
        assertThat(finding(OK_FINDING.replace("\"side\"", "\"commit\": \"x\", \"side\""))
                        .problems())
                .singleElement()
                .asString()
                .contains("evidence 1 has an unknown field \"commit\"");
    }

    @Test
    void aLearnFileMustBeAString() {
        String payload = "{\"module\": \"svc\", \"question\": \"q?\", \"files\": [7]}";

        assertThat(world.validate(ProposalKind.LEARN, "svc", payload).problems())
                .singleElement()
                .asString()
                .isEqualTo("files: entry 1 must be a string");
    }

    @Test
    void aFlowNeedsAnEntryObject() {
        String payload = FlowValidatorTest.SAVE_FLOW.replaceAll("\"entry\": \\{[^}]*},", "");

        assertThat(flow(payload).problems()).singleElement().asString().isEqualTo("entry is missing");
        assertThat(flow(FlowValidatorTest.SAVE_FLOW.replaceAll("\"entry\": \\{[^}]*}", "\"entry\": \"x\""))
                        .problems())
                .singleElement()
                .asString()
                .isEqualTo("entry must be an object");
    }

    @Test
    void aFlowEntryKindIsAnEntryPointKind() {
        assertThat(flow(FlowValidatorTest.SAVE_FLOW.replace("\"REST\"", "\"SOAP\""))
                        .problems())
                .singleElement()
                .asString()
                .contains("entry: kind \"SOAP\" is not one of");
    }

    @Test
    void aFlowEntryKindMayBeLeftToTheIndex() {
        Validation v = flow(FlowValidatorTest.SAVE_FLOW.replace("\"kind\": \"REST\", ", ""));

        assertThat(v.ok()).isTrue();
        assertThat(v.normalized().orElseThrow()).contains("\"kind\":\"REST\"");
    }

    @Test
    void stepLinesAreChecked() {
        assertThat(flow(FlowValidatorTest.SAVE_FLOW.replace("\"line\": 5", "\"endLine\": 5"))
                        .problems())
                .singleElement()
                .asString()
                .isEqualTo("step 1: endLine needs line");
        assertThat(flow(FlowValidatorTest.SAVE_FLOW.replace("\"line\": 5", "\"line\": 6, \"endLine\": 5"))
                        .problems())
                .singleElement()
                .asString()
                .isEqualTo("step 1: endLine 5 is before line 6");
        Validation range = flow(FlowValidatorTest.SAVE_FLOW.replace("\"line\": 5", "\"line\": 5, \"endLine\": 6"));
        assertThat(range.ok()).isTrue();
        assertThat(range.normalized().orElseThrow()).contains("\"lines\":[3,4]");
    }

    @Test
    void aStepMustBeAnObject() {
        String payload = FlowValidatorTest.SAVE_FLOW.replace(
                "{\"id\": \"svc.JdbcOrderDao#save(svc.Order)\", \"edge\": \"dispatch\"}", "\"svc.JdbcOrderDao\"");

        assertThat(flow(payload).problems()).singleElement().asString().contains("step 2 must be an object");
    }

    @Test
    void aStepEdgeIsOneOfTheFive() {
        assertThat(flow(FlowValidatorTest.SAVE_FLOW.replace("\"dispatch\"", "\"jump\""))
                        .problems())
                .singleElement()
                .asString()
                .contains("step 2: edge \"jump\" is not one of [call, dispatch, ref, via, skip]");
    }

    @Test
    void aViaNotInTheIndexIsRejected() {
        String payload = FlowValidatorTest.SAVE_FLOW.replace(
                "\"edge\": \"dispatch\"", "\"edge\": \"via\", \"via\": \"svc.Gone#wrap()\"");

        assertThat(flow(payload).problems())
                .singleElement()
                .asString()
                .contains("via \"svc.Gone#wrap()\" is not in the" + " index");
    }

    @Test
    void flowTextsAreBounded() {
        String name = FlowValidatorTest.SAVE_FLOW.replace("Save an order", "%s");
        assertThat(flow(name.formatted("n".repeat(200))).ok()).isTrue();
        assertThat(flow(name.formatted("n".repeat(201))).problems())
                .singleElement()
                .asString()
                .startsWith("name is");

        String description =
                FlowValidatorTest.SAVE_FLOW.replace("\"question\"", "\"description\": \"%s\", \"question\"");
        assertThat(flow(description.formatted("d".repeat(300))).ok()).isTrue();
        assertThat(flow(description.formatted("d".repeat(301))).problems())
                .singleElement()
                .asString()
                .startsWith("description is");

        String question = FlowValidatorTest.SAVE_FLOW.replace("how is an order stored?", "%s");
        assertThat(flow(question.formatted("q".repeat(501))).problems())
                .singleElement()
                .asString()
                .startsWith("question is");
    }

    @Test
    void aMalformedFlowIdIsRejected() {
        String payload = FlowValidatorTest.SAVE_FLOW.replace("\"name\"", "\"id\": \"F-1\", \"name\"");

        assertThat(flow(payload).problems()).singleElement().asString().contains("is not a flow id");
    }

    @Test
    void aFileOverTheSizeLimitCantBeCited() {
        try (ProposalWorld other = new ProposalWorld(tempDir.resolve("tiny"))) {
            ProposalSources tiny = new ProposalSources(
                    other.reader,
                    other.checkout,
                    other.git,
                    other.git,
                    other.facts,
                    () -> other.head.get(),
                    new dev.joao.skeptic.overlay.propose.ProposalLimits(
                            10, 300, 10, 500, 500, 10, 200, 300, 200, 30, 2_000, 1_000, 10, 8, 5_000));

            Validation v = new ProposalValidator(tiny)
                    .validate(other.context(), ProposalKind.FINDING, "svc", OK_FINDING, false);

            assertThat(v.problems()).singleElement().asString().contains("is too large to compare");
        }
    }

    @Test
    void anIndexStillIndexingRunsNoSymbolCheck() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("indexing"), false)) {
            ProposalSources sources = new ProposalSources(
                    bare.reader, bare.checkout, bare.git, bare.git, indexing(bare.facts), () -> bare.head.get());

            Validation v = new ProposalValidator(sources)
                    .validate(bare.context(), ProposalKind.FLOW, "web", FlowValidatorTest.SAVE_FLOW, false);

            assertThat(v.notRun()).singleElement().asString().contains("is indexing");
            assertThat(v.problems()).isEmpty();
        }
    }

    /** The facts, with every commit's status {@code INDEXING}. */
    private static CodeFacts indexing(CodeFacts facts) {
        return (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("status")) {
                        return Optional.of(
                                new IndexStatus((CommitSha) args[0], IndexStatus.State.INDEXING, 0, 0, Map.of()));
                    }
                    try {
                        return method.invoke(facts, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
