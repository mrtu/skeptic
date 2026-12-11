package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.propose.ProposalLimits;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DESIGN §10's flow rules in the version 1 shape (overlay format P4), each passing and failing. */
class FlowValidatorTest {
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

    /** {@code POST /orders} to the service's save (base line 5, overlay line 3), then by dispatch to the JDBC DAO. */
    static final String SAVE_FLOW = """
            {"module": "web", "name": "Save an order", "question": "how is an order stored?",
             "entry": {"kind": "REST", "id": "web.Api#post(svc.Order)"},
             "steps": [
               {"id": "svc.OrderService#save(svc.Order)", "edge": "call", "line": 5, "note": "checks nothing"},
               {"id": "svc.JdbcOrderDao#save(svc.Order)", "edge": "dispatch"}
             ]}
            """;

    private Validation validate(String payload) {
        return world.validate(ProposalKind.FLOW, "web", payload);
    }

    private static String flow(String entry, String steps) {
        return """
                {"module": "web", "name": "A flow", "entry": {"id": "%s"}, "steps": [%s]}
                """.formatted(entry, steps);
    }

    private static String step(String id, String edge) {
        return "{\"id\": \"" + id + "\", \"edge\": \"" + edge + "\"}";
    }

    @Test
    void aFlowWhoseStepsAndEdgesHoldIsOkInOverlayNumbering() {
        Validation v = validate(SAVE_FLOW);

        assertThat(v.problems()).isEmpty();
        assertThat(v.ok()).isTrue();
        String id = FlowValidator.flowId(
                "web",
                SymbolId.of(ProposalWorld.POST),
                List.of(SymbolId.of(ProposalWorld.SAVE), SymbolId.of(ProposalWorld.JDBC_SAVE)));
        assertThat(v.normalized().orElseThrow())
                .contains("\"id\":\"" + id + "\"")
                .contains(
                        "\"entry\":{\"kind\":\"REST\",\"id\":\"web.Api#post(svc.Order)\",\"display\":\"POST /orders\"}")
                .contains("{\"id\":\"svc.OrderService#save(svc.Order)\",\"file\":\"/svc/OrderService.java\","
                        + "\"edge\":\"call\",\"note\":\"checks nothing\",\"lines\":[3,3]}")
                .contains("\"at\":\"" + world.overlay.hex() + "\"")
                .contains("\"by\":{\"kind\":\"agent\",\"session\":\"" + world.job.value() + "\"}");
        assertThat(id).matches("FL-[0-9a-f]{12}");
    }

    @Test
    void aStepMissingFromTheIndexIsRejected() {
        Validation v = validate(flow(ProposalWorld.POST, step("svc.OrderService#gone()", "call")));

        assertThat(v.problems()).singleElement().asString().contains("is not in the index at the overlay commit");
    }

    @Test
    void anEntryThatIsNoEntryPointIsRejected() {
        Validation v = world.validate(
                ProposalKind.FLOW,
                "svc",
                flow(ProposalWorld.SAVE, step(ProposalWorld.DAO_SAVE, "call")).replace("\"web\"", "\"svc\""));

        assertThat(v.problems()).singleElement().asString().contains("is not an entry point");
    }

    @Test
    void anEntryOfAnotherModuleIsRejected() {
        Validation v = world.validate(
                ProposalKind.FLOW,
                "svc",
                flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "call")).replace("\"web\"", "\"svc\""));

        assertThat(v.problems()).singleElement().asString().contains("belongs to the module of its entry point");
    }

    @Test
    void anEntryOfTheWrongKindIsRejected() {
        String payload = flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "call"))
                .replace("{\"id\": \"web.Api", "{\"kind\": \"MAIN\", \"id\": \"web.Api");

        assertThat(validate(payload).problems()).singleElement().asString().contains("not MAIN");
    }

    @Test
    void aCallEdgeNeedsAResolvedCall() {
        assertThat(validate(flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "call")))
                        .ok())
                .isTrue();
        assertThat(validate(flow(ProposalWorld.POST, step(ProposalWorld.JDBC_SAVE, "call")))
                        .problems())
                .singleElement()
                .asString()
                .contains("the call edge from Api#post to JdbcOrderDao#save does not hold")
                .contains("no resolved call");
    }

    @Test
    void aCallTheIndexMatchedByNameOnlyIsNotConfirmed() {
        assertThat(validate(flow(ProposalWorld.POST, step(ProposalWorld.CHARGE, "call")))
                        .problems())
                .singleElement()
                .asString()
                .contains("by name only");
    }

    @Test
    void aDispatchEdgeNeedsACallToAMethodTheStepOverrides() {
        String ok = flow(
                ProposalWorld.POST, step(ProposalWorld.SAVE, "call") + "," + step(ProposalWorld.JDBC_SAVE, "dispatch"));
        String bad = flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "dispatch"));

        assertThat(validate(ok).ok()).isTrue();
        assertThat(validate(bad).problems()).singleElement().asString().contains("it overrides none");
    }

    @Test
    void aRefEdgeNeedsAMethodReference() {
        assertThat(validate(flow(ProposalWorld.BATCH, step(ProposalWorld.SAVE, "ref")))
                        .ok())
                .isTrue();
        assertThat(validate(flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "ref")))
                        .problems())
                .singleElement()
                .asString()
                .contains("no method reference or lambda");
    }

    @Test
    void aBatchReachesSaveByReferenceNotByCall() {
        assertThat(validate(flow(ProposalWorld.BATCH, step(ProposalWorld.SAVE, "call")))
                        .problems())
                .singleElement()
                .asString()
                .contains("no resolved call");
    }

    @Test
    void aViaEdgeNeedsAReferenceToTheWrapper() {
        String ok = flow(
                ProposalWorld.BATCH,
                "{\"id\": \"" + ProposalWorld.SAVE + "\", \"edge\": \"via\", \"via\": \"" + ProposalWorld.SYNC + "\"}");
        String wrongWrapper = ok.replace(ProposalWorld.SYNC, ProposalWorld.DAO_SAVE);
        String noWrapper = flow(ProposalWorld.BATCH, step(ProposalWorld.SAVE, "via"));
        String viaOnCall = ok.replace("\"edge\": \"via\"", "\"edge\": \"ref\"");

        assertThat(validate(ok).ok()).isTrue();
        assertThat(validate(wrongWrapper).problems())
                .singleElement()
                .asString()
                .contains("no resolved reference to" + " the wrapper");
        assertThat(validate(noWrapper).problems()).singleElement().asString().contains("names its wrapper in via");
        assertThat(validate(viaOnCall).problems()).singleElement().asString().contains("only for a via edge");
    }

    @Test
    void aSkipEdgeFoldsCallsUpToTheDepth() {
        String payload = flow(ProposalWorld.POST, step(ProposalWorld.JDBC_SAVE, "skip"));
        ProposalLimits shallow =
                new ProposalLimits(10, 300, 10, 500, 500, 10, 200, 300, 200, 30, 2_000, 1_000, 4L << 20, 1, 5_000);

        assertThat(validate(payload).ok()).isTrue();
        assertThat(new ProposalValidator(world.sources(shallow))
                        .validate(world.context(), ProposalKind.FLOW, "web", payload, false)
                        .problems())
                .singleElement()
                .asString()
                .contains("not reachable within 1 calls");
    }

    @Test
    void citedLinesThatChangedSinceTheOverlayCommitAreRejected() {
        String payload = SAVE_FLOW.replace("\"line\": 5", "\"line\": 9");

        assertThat(validate(payload).problems()).anySatisfy(p -> assertThat(p).contains("changed or are gone"));
    }

    @Test
    void citedLinesOutsideTheStepAreRejected() {
        String payload = SAVE_FLOW.replace("\"line\": 5", "\"line\": 12");

        assertThat(validate(payload).problems()).singleElement().asString().contains("are outside OrderService#save");
    }

    @Test
    void aFileOtherThanTheStepsIsRejected() {
        String payload = SAVE_FLOW.replace("\"line\": 5", "\"file\": \"/svc/OrderDao.java\"");

        assertThat(validate(payload).problems())
                .singleElement()
                .asString()
                .contains("is not where OrderService#save" + " is declared");
    }

    @Test
    void notesAreAtMost200CharactersOnOneLine() {
        String at = SAVE_FLOW.replace("checks nothing", "n".repeat(200));

        assertThat(validate(at).ok()).isTrue();
        assertThat(validate(SAVE_FLOW.replace("checks nothing", "n".repeat(201)))
                        .problems())
                .singleElement()
                .asString()
                .contains("over the limit of 200");
        assertThat(validate(SAVE_FLOW.replace("checks nothing", "two\\nlines")).problems())
                .singleElement()
                .asString()
                .contains("line break");
        assertThat(validate(SAVE_FLOW.replace("checks nothing", "--repo x")).problems())
                .singleElement()
                .asString()
                .contains("starts with '-'");
    }

    @Test
    void anExistingQuestionIsAConflictUntilTheUserReplacesIt() {
        String payload = SAVE_FLOW.replace("how is an order stored?", "How is an order paid");

        Validation proposed = validate(payload);
        Validation replaced = world.validate(ProposalKind.FLOW, "web", payload, true);

        assertThat(proposed.problems()).isEmpty();
        assertThat(proposed.ok()).isFalse();
        assertThat(proposed.conflicts()).singleElement().satisfies(c -> {
            assertThat(c.what()).contains("flow question");
            assertThat(c.existing()).contains("how is an order paid?");
        });
        assertThat(replaced.ok()).isTrue();
    }

    @Test
    void anExistingFlowIdIsAConflict() {
        String id =
                FlowValidator.flowId("web", SymbolId.of(ProposalWorld.POST), List.of(SymbolId.of(ProposalWorld.SAVE)));
        world.write("web/.ai/flows.json", "{\"flows\": [{\"id\": \"" + id + "\", \"name\": \"Old\"}]}");

        Validation v = validate(flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "call")));

        assertThat(v.conflicts())
                .singleElement()
                .satisfies(c -> assertThat(c.what()).isEqualTo("flow " + id));
    }

    @Test
    void aGivenIdMustBeTheFlowsOwn() {
        String payload = flow(ProposalWorld.POST, step(ProposalWorld.SAVE, "call"))
                .replace("\"name\"", "\"id\": \"FL-123456\", \"name\"");

        assertThat(validate(payload).problems()).singleElement().asString().contains("is not this flow's id");
    }

    @Test
    void provenanceFromThePayloadIsRefused() {
        String payload = SAVE_FLOW.replace("\"name\"", "\"by\": {\"kind\": \"user\"}, \"name\"");

        assertThat(validate(payload).problems()).singleElement().asString().contains("unknown field \"by\"");
    }

    @Test
    void atMostThirtySteps() {
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < 31; i++) {
            steps.append(i == 0 ? "" : ",").append(step(ProposalWorld.SAVE, "skip"));
        }

        assertThat(validate(flow(ProposalWorld.POST, steps.toString())).problems())
                .singleElement()
                .asString()
                .contains("has 31 items");
    }

    @Test
    void withoutAnIndexTheSymbolAndEdgeChecksAreNotRun() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("bare"), false)) {
            Validation v = bare.validate(ProposalKind.FLOW, "web", SAVE_FLOW);

            assertThat(v.problems()).isEmpty();
            assertThat(v.outcome()).isEqualTo(Validation.Outcome.INCOMPLETE);
            assertThat(v.notRun()).singleElement().asString().contains("symbol and edge checks");
        }
    }

    @Test
    void aUsersFlowIsMarkedAsTheUsers() {
        Validation v = new ProposalValidator(world.sources())
                .validate(world.userContext(), ProposalKind.FLOW, "web", SAVE_FLOW, false);

        assertThat(v.normalized().orElseThrow()).contains("\"by\":{\"kind\":\"user\"}");
    }
}
