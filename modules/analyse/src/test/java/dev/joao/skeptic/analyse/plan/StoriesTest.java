package dev.joao.skeptic.analyse.plan;

import static dev.joao.skeptic.analyse.impact.PrFixture.entry;
import static dev.joao.skeptic.analyse.impact.PrFixture.site;
import static dev.joao.skeptic.analyse.impact.PrFixture.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/** Explain mode's stories beyond the golden: folding, sources, overlay flows and what limits a story. */
class StoriesTest {
    static final String P = "src/main/java/a/service/Svc.java";
    static final String WORK = "a.Svc#work()";
    static final EntryPointFact EP = entry("a.Api#get()", EntryPointKind.GRAPHQL_QUERY, "GraphQL query get");

    static PrFixture work() {
        return new PrFixture(
                        Map.of(P, src("class Svc {", "    void work() {", "        a();", "    }", "}")),
                        Map.of(P, src("class Svc {", "    void work() {", "        b();", "    }", "}")))
                .ready()
                .modified(SymbolKind.METHOD, WORK, P, "void work()", ChangeKind.BODY);
    }

    /** A path from {@link #EP} down through the given unchanged calls to {@code work}. */
    static EntryPath path(String... between) {
        List<String> chain = new java.util.ArrayList<>();
        chain.add(EP.symbol().value());
        chain.addAll(List.of(between));
        chain.add(WORK);
        List<dev.joao.skeptic.core.code.CallSite> steps = new java.util.ArrayList<>();
        for (int i = 0; i + 1 < chain.size(); i++) {
            steps.add(site(chain.get(i), chain.get(i + 1), P, i + 1, chain.size() - 1 - i));
        }
        return new EntryPath(EP, steps);
    }

    static Story only(PlanReport report) {
        return report.plan().stories().stream()
                .filter(s -> s.kind() == Story.Kind.ENTRY_POINT)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void twoUnchangedCallsInARowStayUnfolded() {
        PrFixture pr = work();
        pr.intel.paths(SymbolId.of(WORK), List.of(path("a.X#x()", "a.Y#y()")));

        Story story = only(Plans.build(pr));

        assertThat(story.tree().stream().map(StoryNode::kind))
                .containsExactly(
                        StoryNode.Kind.ENTRY_POINT, StoryNode.Kind.CALL, StoryNode.Kind.CALL, StoryNode.Kind.CALL);
    }

    @Test
    void moreThanTwoAreFoldedWithTheWeakestEdge() {
        PrFixture pr = work();
        EntryPath p = path("a.X#x()", "a.Y#y()", "a.Z#z()");
        var steps = new java.util.ArrayList<>(p.steps());
        steps.set(1, site("a.X#x()", "a.Y#y()", P, 2, 3, Confidence.NAME, Optional.empty()));
        pr.intel.paths(SymbolId.of(WORK), List.of(new EntryPath(EP, steps)));

        Story story = only(Plans.build(pr));

        StoryNode fold = story.tree().get(1);
        assertThat(fold.kind()).isEqualTo(StoryNode.Kind.FOLDED);
        assertThat(fold.label()).isEqualTo("3 calls");
        assertThat(fold.folded())
                .containsExactly(SymbolId.of("a.X#x()"), SymbolId.of("a.Y#y()"), SymbolId.of("a.Z#z()"));
        assertThat(fold.edge()).contains(EdgeProvenance.BY_NAME);
        assertThat(story.tree().get(2).parent()).hasValue(1);
        assertThat(story.tree().get(2).symbol()).contains(SymbolId.of(WORK));
    }

    @Test
    void storiesComeFromTheIndexUntilOverlayFlowsExist() {
        PrFixture pr = work();
        pr.intel.paths(SymbolId.of(WORK), List.of(path("a.X#x()")));

        Story story = only(Plans.build(pr));

        assertThat(story.source()).isEqualTo(StorySource.INDEX);
        assertThat(story.tree()).noneMatch(StoryNode::overlay);
    }

    @Test
    void anOverlayFlowAloneGivesAnOverlayStoryWithItsUnconfirmedEdgesDashed() {
        PrFixture pr = work();
        OverlayFlow flow =
                new OverlayFlow("How is a get served?", EP, List.of(SymbolId.of("a.X#x()"), SymbolId.of(WORK)), false);

        Story story = only(Plans.build(pr, List.of(), RiskWeights.defaults(), List.of(flow)));

        assertThat(story.source()).isEqualTo(StorySource.OVERLAY);
        assertThat(story.tree()).allMatch(StoryNode::overlay);
        assertThat(story.tree().get(1).edge()).contains(EdgeProvenance.OVERLAY);
        assertThat(story.steps()).containsExactly(SymbolId.of(WORK));
        assertThat(story.notes()).isEmpty();
    }

    @Test
    void overlayAndIndexMergeWithOverlayPathsFirstAndConfirmedEdgesResolved() {
        PrFixture pr = new PrFixture(
                        Map.of(
                                P,
                                src(
                                        "class Svc {",
                                        "    void work() {",
                                        "        a();",
                                        "    }",
                                        "    void more() {",
                                        "        a();",
                                        "    }",
                                        "}")),
                        Map.of(
                                P,
                                src(
                                        "class Svc {",
                                        "    void work() {",
                                        "        b();",
                                        "    }",
                                        "    void more() {",
                                        "        b();",
                                        "    }",
                                        "}")))
                .ready()
                .modified(SymbolKind.METHOD, WORK, P, "void work()", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, "a.Svc#more()", P, "void more()", ChangeKind.BODY);
        pr.intel.paths(SymbolId.of(WORK), List.of(path("a.X#x()")));
        pr.intel.paths(
                SymbolId.of("a.Svc#more()"),
                List.of(new EntryPath(EP, List.of(site(EP.symbol().value(), "a.Svc#more()", P, 1, 1)))));
        // The index risks "more" higher, so without the overlay it would come first
        var signal = Plans.signal("broad-catch", Optional.of("a.Svc#more()"), Optional.empty(), OptionalInt.empty(), 5);
        OverlayFlow flow =
                new OverlayFlow("How is a get served?", EP, List.of(SymbolId.of("a.X#x()"), SymbolId.of(WORK)), true);

        Story story = only(Plans.build(pr, List.of(signal), RiskWeights.defaults(), List.of(flow)));

        assertThat(story.source()).isEqualTo(StorySource.BOTH);
        assertThat(story.tree().get(1).symbol()).contains(SymbolId.of("a.X#x()"));
        assertThat(story.tree().get(1).overlay()).isTrue();
        assertThat(story.tree().get(1).edge()).contains(EdgeProvenance.RESOLVED);
        assertThat(story.tree().getLast().symbol()).contains(SymbolId.of("a.Svc#more()"));
        assertThat(story.tree().getLast().overlay()).isFalse();
        assertThat(story.steps()).containsExactly(SymbolId.of(WORK), SymbolId.of("a.Svc#more()"));
        assertThat(story.notes()).singleElement().asString().contains("\"How is a get served?\" is stale");
    }

    @Test
    void anOverlayFlowWithoutChangedCodeMakesNoStory() {
        PrFixture pr = work();
        OverlayFlow flow = new OverlayFlow("Other", EP, List.of(SymbolId.of("a.X#x()")), false);

        assertThat(Plans.build(pr, List.of(), RiskWeights.defaults(), List.of(flow))
                        .plan()
                        .stories())
                .noneMatch(s -> s.kind() == Story.Kind.ENTRY_POINT);
    }

    @Test
    void aCutSearchIsNotedOnTheStoriesItReaches() {
        PrFixture pr = work();
        pr.intel.paths(SymbolId.of(WORK), new PathResult(List.of(path()), true));

        Story story = only(Plans.build(pr));

        assertThat(story.notes())
                .singleElement()
                .asString()
                .contains("Svc#work")
                .contains("truncated");
    }

    @Test
    void codeReachedFromNoEntryPointIsOneStoryPerLayerSayingWhy() {
        PrFixture pr = work();
        pr.intel.paths(SymbolId.of(WORK), new PathResult(List.of(), true));

        PlanReport report = Plans.build(pr);

        assertThat(report.plan().stories()).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo(Story.Kind.NOT_ON_PATH);
            assertThat(s.title()).isEqualTo("Not on any path: services");
            assertThat(s.layer()).contains("services");
            assertThat(s.traced()).isFalse();
            assertThat(s.notes()).singleElement().asString().contains("not searched completely");
            assertThat(s.id()).isEqualTo("S1");
            assertThat(s.tree())
                    .singleElement()
                    .satisfies(n -> assertThat(n.parent()).isEmpty());
        });
    }

    @Test
    void aStoryIsValidated() {
        assertThatThrownBy(() -> new Story(
                        "S1",
                        0,
                        Story.Kind.NOT_ON_PATH,
                        "t",
                        Optional.empty(),
                        Optional.of("x"),
                        StorySource.INDEX,
                        List.of(),
                        List.of(),
                        0,
                        List.of(),
                        List.of(),
                        true,
                        List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Story(
                        "S1",
                        1,
                        Story.Kind.ENTRY_POINT,
                        "t",
                        Optional.empty(),
                        Optional.empty(),
                        StorySource.INDEX,
                        List.of(),
                        List.of(),
                        0,
                        List.of(),
                        List.of(),
                        true,
                        List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StoryNode(
                        1,
                        OptionalInt.of(1),
                        StoryNode.Kind.CALL,
                        Optional.empty(),
                        "x",
                        false,
                        List.of(),
                        Optional.empty(),
                        Optional.of(EdgeProvenance.RESOLVED),
                        Optional.empty(),
                        List.of(),
                        OptionalInt.empty(),
                        false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StoryNode(
                        1,
                        OptionalInt.of(0),
                        StoryNode.Kind.CALL,
                        Optional.empty(),
                        "x",
                        false,
                        List.of(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(),
                        OptionalInt.empty(),
                        false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
