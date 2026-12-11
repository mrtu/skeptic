package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.GraphqlFieldRemovedDetector;
import dev.joao.skeptic.analyse.internal.signals.GraphqlFieldRetypedDetector;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/** {@code graphql-field-removed} and {@code graphql-field-retyped}, which read the same schema files. */
class GraphqlFieldDetectorsTest {
    private static final String SCHEMA = "schema/experiment.graphqls";
    private static final String BASE = src(
            "type Query {",
            "  experiment(id: ID!): Experiment",
            "  experiments(first: Int): [Experiment!]!",
            "}",
            "type Experiment {",
            "  id: ID!",
            "  name: String",
            "}");

    private static List<Signal> removed(Map<String, String> base, Map<String, String> head) {
        return Pr.of(base, head).signals(new GraphqlFieldRemovedDetector());
    }

    private static List<Signal> retyped(Map<String, String> base, Map<String, String> head) {
        return Pr.of(base, head).signals(new GraphqlFieldRetypedDetector());
    }

    @Test
    void aFieldGoneFromTheSchemaIsRemoved() {
        List<Signal> signals = removed(Map.of(SCHEMA, BASE), Map.of(SCHEMA, BASE.replace("  name: String\n", "")));

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("graphql-field-removed");
            assertThat(s.path()).contains(RepoPath.of(SCHEMA));
            assertThat(s.line()).isEmpty();
            assertThat(s.message()).contains("\"Experiment.name\"").contains("line 7");
        });
    }

    @Test
    void aFieldMovedToAnotherChangedSchemaFileIsNotRemoved() {
        String other = "schema/more.graphqls";
        Map<String, String> base = Map.of(SCHEMA, BASE, other, src("type Other {", "  x: Int", "}"));
        Map<String, String> head = Map.of(
                SCHEMA,
                BASE.replace("  name: String\n", ""),
                other,
                src("type Other {", "  x: Int", "}", "extend type Experiment {", "  name: String", "}"));

        assertThat(removed(base, head)).isEmpty();
    }

    @Test
    void anUnparseableHeadJudgesNoRemoval() {
        Pr pr = Pr.of(Map.of(SCHEMA, BASE), Map.of(SCHEMA, "type Query {\n  broken(\n"));

        SignalReport report = pr.run(new GraphqlFieldRemovedDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("graphql-field-removed").orElseThrow().status())
                .isEqualTo(DetectorOutcome.Status.PARTIAL);
    }

    @Test
    void aFieldWhoseTypeChangedIsRetyped() {
        List<Signal> signals = retyped(Map.of(SCHEMA, BASE), Map.of(SCHEMA, BASE.replace("name: String", "name: Int")));

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("graphql-field-retyped");
            assertThat(s.line()).isEqualTo(OptionalInt.of(7));
            assertThat(s.message()).contains("\"Experiment.name\"").contains("\"String\" is now \"Int\"");
        });
    }

    @Test
    void aChangedOrRemovedArgumentOrANewRequiredOneIsRetyped() {
        assertThat(retyped(Map.of(SCHEMA, BASE), Map.of(SCHEMA, BASE.replace("(id: ID!)", "(id: String!)"))))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("argument \"id\""));
        assertThat(retyped(Map.of(SCHEMA, BASE), Map.of(SCHEMA, BASE.replace("(first: Int)", ""))))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("argument \"first\" removed"));
        assertThat(retyped(
                        Map.of(SCHEMA, BASE), Map.of(SCHEMA, BASE.replace("(first: Int)", "(first: Int, org: ID!)"))))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("required argument \"org\" added"));
    }

    @Test
    void anOptionalOrDefaultedNewArgumentIsNotRetyped() {
        assertThat(retyped(
                        Map.of(SCHEMA, BASE),
                        Map.of(SCHEMA, BASE.replace("(first: Int)", "(first: Int, after: String, n: Int! = 5)"))))
                .isEmpty();
    }

    @Test
    void anAddedFieldIsNeitherRemovedNorRetyped() {
        Map<String, String> head =
                Map.of(SCHEMA, BASE.replace("  name: String\n", "  name: String\n  owner: String\n"));

        assertThat(removed(Map.of(SCHEMA, BASE), head)).isEmpty();
        assertThat(retyped(Map.of(SCHEMA, BASE), head)).isEmpty();
    }
}
