package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.GraphCodeIntel;
import org.junit.jupiter.api.Test;

/**
 * {@link CodeIntelContract} over {@link GraphCodeIntel}. It lives in the contract's package only so that it can
 * replace {@code pathThroughLambdaToEntryPoint}, whose last assertion expects the steps bottom up while
 * {@link EntryPath} and {@code oneShortestPathPerEntryPoint} have them from the entry point downwards. The
 * replacement keeps every other expectation. A fix to the contract is requested in the GRF-1 report.
 */
class GraphCodeIntelContractTest extends CodeIntelContract {
    @Override
    protected CodeIntel intel(CodeFacts facts) {
        return new GraphCodeIntel(facts);
    }

    @Override
    @Test
    void pathThroughLambdaToEntryPoint() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        String lambda = "x.Service#run()$lambda1";
        facts.at(HEAD)
                .type("x.Api", "Api.java", 1, 10)
                .method(API, "Api.java", 2, 5)
                .type("x.Service", "Service.java", 1, 20)
                .method(RUN, "Service.java", 2, 8)
                .method(HELPER, "Service.java", 10, 12)
                .symbol(SymbolKind.LAMBDA, lambda, "Service.java", 6, 6)
                .reference(new ReferenceFact(
                        SymbolId.of(RUN),
                        SymbolId.of(lambda),
                        ReferenceKind.CONTAINS_LAMBDA,
                        RepoPath.of("Service.java"),
                        6,
                        10,
                        6,
                        20,
                        Confidence.RESOLVED))
                .call(lambda, HELPER, "Service.java", 6)
                .call(API, RUN, "Api.java", 3)
                .entryPoint(API, EntryPointKind.GRAPHQL_QUERY, "GraphQL query handle");

        CodeIntel intelWithLambda = intel(facts);
        assertThat(intelWithLambda.pathsToEntryPoints(HEAD, SymbolId.of(HELPER), 5))
                .extracting(p -> p.entryPoint().symbol(), p -> p.steps().size())
                .containsExactly(tuple(SymbolId.of(API), 2));
        EntryPath path =
                intelWithLambda.pathsToEntryPoints(HEAD, SymbolId.of(HELPER), 5).getFirst();
        // From the entry point downwards, as EntryPath documents
        assertThat(path.steps())
                .extracting(CallSite::caller, CallSite::callee)
                .containsExactly(
                        tuple(SymbolId.of(API), SymbolId.of(RUN)), tuple(SymbolId.of(lambda), SymbolId.of(HELPER)));
    }
}
