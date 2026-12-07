package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.mcp.internal.submit.FindingQuota;
import dev.joao.skeptic.mcp.internal.submit.HintQuota;
import dev.joao.skeptic.mcp.internal.submit.OverlayProposalHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitDispositionHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitFindingHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitHintHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handlers store only through {@link SubmissionSink} and {@link ProposalSink} and read only through the git ports:
 * a spy on each sees every accepted call, a rejected call reaches no sink, and no tool can enqueue, export, promote
 * or apply (DESIGN §8).
 */
final class SinkOnlyTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(true);

    @Test
    void acceptedFindingReachesTheSubmissionSinkOnce() {
        out(registry.call(f.scope, "submit_finding", f.finding()));
        assertThat(f.submissions.calls).singleElement().isInstanceOf(FindingSubmission.class);
        assertThat(f.proposals.calls).isEmpty();
        assertThat(f.findings.findings(SubmitFixture.PR)).hasSize(1);
    }

    @Test
    void acceptedDispositionAndHintReachTheSubmissionSinkOnceEach() {
        registry.call(
                f.scope,
                "submit_disposition",
                f.mapper
                        .createObjectNode()
                        .put("id", "101-B1")
                        .put("disposition", "open")
                        .put("rationale", "r"));
        registry.call(
                f.scope,
                "submit_hint",
                f.mapper.createObjectNode().put("kind", "risk").put("text", "t"));
        assertThat(f.submissions.calls)
                .hasSize(2)
                .hasExactlyElementsOfTypes(DispositionSubmission.class, HintSubmission.class);
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void acceptedProposalReachesTheProposalSinkOnly() {
        registry.call(
                f.scope,
                "overlay_flag",
                f.mapper
                        .createObjectNode()
                        .put("module", "polymon")
                        .put("symbol", "Svc")
                        .put("note", "n"));
        assertThat(f.proposals.calls)
                .singleElement()
                .satisfies(p -> assertThat(p.kind()).isEqualTo(ProposalKind.FLAG));
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void rejectedCallsReachNoSink() {
        ObjectNode bad = f.finding();
        SubmitFixture.array(bad, "anchors").removeAll().add(f.primary(3, "nope"));
        registry.call(f.scope, "submit_finding", bad);
        registry.call(
                f.scope,
                "submit_disposition",
                f.mapper
                        .createObjectNode()
                        .put("id", "101-W9")
                        .put("disposition", "open")
                        .put("rationale", "r"));
        registry.call(
                f.scope,
                "submit_hint",
                f.mapper.createObjectNode().put("kind", "risk").put("text", " "));
        registry.call(
                f.scope,
                "overlay_flag",
                f.mapper
                        .createObjectNode()
                        .put("module", "")
                        .put("symbol", "Svc")
                        .put("note", "n"));
        // Refused by the registry before any handler runs
        registry.call(f.scope, "submit_finding", f.finding().put("severity", "fatal"));

        assertThat(f.submissions.calls).isEmpty();
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void gitIsOnlyReadThroughBlobAndDiff() {
        registry.call(f.scope, "submit_finding", f.finding());
        ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "t");
        hint.set("anchor", f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;", "related"));
        registry.call(f.scope, "submit_hint", hint);
        ObjectNode evidence = f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("kind", "bug")
                .put("severity", "low")
                .put("summary", "s");
        evidence.putArray("evidence").addObject().put("path", "src/Svc.java").put("line", 1);
        registry.call(f.scope, "overlay_finding", evidence);

        assertThat(f.git.calls).isNotEmpty().allMatch(c -> c.startsWith("blob ") || c.equals("diff"));
    }

    @Test
    void registrationTakesOnlyTheSinksAndReadOnlyGitPorts() {
        Set<Class<?>> allowed = Set.of(
                ToolRegistry.class,
                SubmissionSink.class,
                ProposalSink.class,
                GitObjects.class,
                DiffSource.class,
                ObjectMapper.class,
                boolean.class,
                ProposalKind.class,
                // per-job caps and the read-only counts they start from (F3-5): no capability
                HintQuota.class,
                FindingQuota.class,
                StoredCounts.class);
        Stream<Class<?>[]> parameters = Stream.concat(
                Arrays.stream(SubmitTools.class.getMethods())
                        .filter(m -> Modifier.isStatic(m.getModifiers()))
                        .filter(m -> m.getDeclaringClass() == SubmitTools.class)
                        .map(Method::getParameterTypes),
                Stream.of(
                                SubmitFindingHandler.class,
                                SubmitDispositionHandler.class,
                                SubmitHintHandler.class,
                                OverlayProposalHandler.class)
                        .flatMap(c -> Arrays.stream(c.getConstructors()))
                        .map(Constructor::getParameterTypes));
        assertThat(parameters.flatMap(Arrays::stream)).isNotEmpty().allMatch(allowed::contains);
    }

    @Test
    void noRegisteredToolEnqueuesExportsPromotesOrApplies() {
        assertThat(registry.listTools())
                .allMatch(name -> name.startsWith("submit_") || name.startsWith("overlay_"))
                .noneMatch(name -> name.matches(".*(enqueue|export|promote|apply|job|push|commit).*"));
    }
}
