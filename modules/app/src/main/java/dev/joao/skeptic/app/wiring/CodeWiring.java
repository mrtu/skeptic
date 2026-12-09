package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.wiring.IndexWiring.IndexDatabase;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.mcp.nav.CompileErrorSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Code intelligence (DESIGN §9): the facts the Java index recorded in {@code index.db}, and the call graph queries over
 * them, for the REST code endpoints and the MCP navigation tools. Everything reads through {@link IndexWiring}'s
 * database on its query pool, so a running index never makes a hover wait behind its writes.
 */
@Configuration(proxyBeanMethods = false)
public class CodeWiring {

    @Bean
    CodeFacts codeFacts(IndexDatabase database) {
        return new SqliteCodeFacts(database.reads());
    }

    /** The bounds on each query. The REST endpoints read {@code maxResults} to say when a list was cut. */
    @Bean
    GraphLimits graphLimits() {
        return GraphLimits.DEFAULT;
    }

    @Bean
    CodeIntel codeIntel(CodeFacts facts, GraphLimits limits) {
        return new GraphCodeIntel(facts, limits);
    }

    /** The index's compile errors for the {@code compile_errors} MCP tool, read on the query pool. */
    @Bean
    CompileErrorSource compileErrorSource(IndexDatabase database) {
        return compileErrors(new IndexStore(database.reads()));
    }

    static CompileErrorSource compileErrors(IndexStore store) {
        return (commit, limit) -> store.compileErrors(commit, limit).stream()
                .map(e -> new CompileErrorSource.CompileError(e.path(), e.line(), e.message()))
                .toList();
    }
}
