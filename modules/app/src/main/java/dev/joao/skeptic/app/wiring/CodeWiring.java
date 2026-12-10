package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.wiring.IndexWiring.IndexDatabase;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.mcp.nav.CompileErrorSource;
import java.util.List;
import java.util.Optional;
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

    /** The bounds on each query. Every list cut at {@code maxResults} says so ({@code truncated}). */
    @Bean
    GraphLimits graphLimits() {
        return GraphLimits.DEFAULT;
    }

    @Bean
    CodeIntel codeIntel(CodeFacts facts, GraphLimits limits) {
        return new GraphCodeIntel(facts, limits);
    }

    /**
     * The index's compile errors for the {@code compile_errors} MCP tool, read on the query pool through the facts, so
     * a pool that stays busy is {@code IndexBusyException} as for every other index read (wave M3b review, N20-1). The
     * tool reads a snapshot's own when it has one.
     */
    @Bean
    CompileErrorSource compileErrorSource(CodeFacts facts, IndexDatabase database) {
        return facts.compileErrors()
                .<CompileErrorSource>map(source -> new CompileErrorSource() {
                    @Override
                    public List<CompileError> errors(CommitSha commit, int limit) {
                        return errors(commit, Optional.empty(), limit);
                    }

                    @Override
                    public List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit) {
                        return source.errors(commit, path, limit);
                    }
                })
                .orElseGet(() -> compileErrors(new IndexStore(database.reads())));
    }

    /**
     * The store's compile errors. A path is read by path in the query (FIX-18 M3-4), so the tool's read limit never
     * hides a file's errors behind other files'.
     */
    static CompileErrorSource compileErrors(IndexStore store) {
        return new CompileErrorSource() {
            @Override
            public List<CompileError> errors(CommitSha commit, int limit) {
                return errors(commit, Optional.empty(), limit);
            }

            @Override
            public List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit) {
                return store.compileErrors(commit, path, limit).stream()
                        .map(e -> new CompileError(e.path(), e.line(), e.message()))
                        .toList();
            }
        };
    }
}
