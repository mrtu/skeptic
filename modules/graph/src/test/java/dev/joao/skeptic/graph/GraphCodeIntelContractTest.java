package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.testing.CodeIntelContract;

/** The shared {@link CodeIntel} contract, against {@link GraphCodeIntel}. */
class GraphCodeIntelContractTest extends CodeIntelContract {
    @Override
    protected CodeIntel intel(CodeFacts facts) {
        return new GraphCodeIntel(facts);
    }
}
