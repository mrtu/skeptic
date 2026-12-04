package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What {@link CodeFacts} must report for {@link #SOURCES}. The real index parses them, and a fake builds
 * the same facts by hand. Note the package does not match the directory, as in netspring.
 *
 * <p><b>Provisional until spike S1 reports</b>, in particular the lambda id format
 * {@code Type#method(params)$lambda1}.
 */
public abstract class CodeFactsContract {
    public static final CommitSha COMMIT = CommitSha.of("c".repeat(40));
    public static final CommitSha NOT_INDEXED = CommitSha.of("d".repeat(40));

    public static final String GREETER = """
            package io.example.app;

            public interface Greeter {
                String greet(String name);
            }
            """;

    public static final String HELLO = """
            package io.example.app;

            public class Hello implements Greeter {
                @Override
                public String greet(String name) {
                    return helper(name);
                }

                private String helper(String name) {
                    return "Hello " + name;
                }
            }
            """;

    public static final String APP = """
            package io.example.app;

            public class App {
                public static void main(String[] args) {
                    Greeter g = new Hello();
                    g.greet("x");
                    Runnable r = () -> new Hello().greet("y");
                    r.run();
                }
            }
            """;

    /** Repo path to content. Indexed together at {@link #COMMIT}. */
    public static final Map<String, String> SOURCES = Map.of(
            "core/src/Greeter.java", GREETER,
            "core/src/Hello.java", HELLO,
            "app/App.java", APP);

    public static final SymbolId GREETER_ID = SymbolId.of("io.example.app.Greeter");
    public static final SymbolId GREET = SymbolId.of("io.example.app.Greeter#greet(java.lang.String)");
    public static final SymbolId HELLO_ID = SymbolId.of("io.example.app.Hello");
    public static final SymbolId HELLO_INIT = SymbolId.of("io.example.app.Hello#Hello()");
    public static final SymbolId HELLO_GREET = SymbolId.of("io.example.app.Hello#greet(java.lang.String)");
    public static final SymbolId HELPER = SymbolId.of("io.example.app.Hello#helper(java.lang.String)");
    public static final SymbolId APP_ID = SymbolId.of("io.example.app.App");
    public static final SymbolId MAIN = SymbolId.of("io.example.app.App#main(java.lang.String[])");
    public static final SymbolId LAMBDA = SymbolId.of("io.example.app.App#main(java.lang.String[])$lambda1");

    /** Indexes {@link #SOURCES} at {@link #COMMIT} and nothing else. */
    protected abstract CodeFacts index(CommitSha commit, Map<String, String> sources);

    protected CodeFacts facts;

    @BeforeEach
    void indexSources() {
        facts = index(COMMIT, SOURCES);
    }

    private static RepoPath p(String path) {
        return RepoPath.of(path);
    }

    @Test
    void reportsIndexStatus() {
        assertThat(facts.status(COMMIT)).hasValueSatisfying(s -> {
            assertThat(s.state()).isEqualTo(IndexStatus.State.READY);
            assertThat(s.files()).isEqualTo(3);
        });
        assertThat(facts.status(NOT_INDEXED)).isEmpty();
        assertThat(facts.symbol(NOT_INDEXED, MAIN)).isEmpty();
    }

    @Test
    void declaresSymbolsWithLocations() {
        SymbolFact helper = facts.symbol(COMMIT, HELPER).orElseThrow();
        assertThat(helper.kind()).isEqualTo(SymbolKind.METHOD);
        assertThat(helper.name()).isEqualTo("helper");
        assertThat(helper.location().path()).isEqualTo(p("core/src/Hello.java"));
        assertThat(helper.location().lines().start()).isEqualTo(9);
        assertThat(helper.location().lines().end()).isEqualTo(11);
        assertThat(helper.enclosing()).contains(HELLO_ID);
        assertThat(facts.symbol(COMMIT, GREETER_ID).orElseThrow().kind()).isEqualTo(SymbolKind.INTERFACE);
        assertThat(facts.symbol(COMMIT, LAMBDA).orElseThrow().kind()).isEqualTo(SymbolKind.LAMBDA);
    }

    @Test
    void findsTheInnermostSymbolAtAPosition() {
        assertThat(facts.symbolAt(COMMIT, p("core/src/Hello.java"), 10, 20)).contains(HELPER);
        assertThat(facts.symbolAt(COMMIT, p("app/App.java"), 7, 30)).contains(LAMBDA);
        assertThat(facts.symbolAt(COMMIT, p("app/App.java"), 1, 1)).isEmpty();
    }

    @Test
    void listsSymbolsOfAFileInSourceOrder() {
        assertThat(facts.symbolsIn(COMMIT, p("core/src/Hello.java")))
                .extracting(SymbolFact::id)
                .containsSubsequence(HELLO_ID, HELLO_GREET, HELPER);
    }

    @Test
    void searchesByName() {
        assertThat(facts.search(COMMIT, "HELP", 10)).extracting(SymbolFact::id).contains(HELPER);
    }

    @Test
    void recordsCallsAgainstTheStaticTarget() {
        // g.greet("x") targets the interface method. Dispatch to Hello#greet is CodeIntel's job
        assertThat(facts.referencesTo(COMMIT, GREET))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::from, ReferenceFact::line, ReferenceFact::confidence)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(MAIN, 6, Confidence.RESOLVED));
        assertThat(facts.referencesTo(COMMIT, HELLO_GREET))
                .extracting(ReferenceFact::from)
                .containsExactly(LAMBDA);
    }

    @Test
    void referencesFromExcludeNestedLambdas() {
        assertThat(facts.referencesFrom(COMMIT, HELLO_GREET))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::target)
                .containsExactly(HELPER);
        assertThat(facts.referencesFrom(COMMIT, MAIN))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::target)
                .doesNotContain(HELLO_GREET);
        assertThat(facts.referencesFrom(COMMIT, MAIN))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(ReferenceFact::target, ReferenceFact::line)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(HELLO_INIT, 5));
    }

    @Test
    void recordsOverridesInBothDirections() {
        assertThat(facts.overriddenBy(COMMIT, GREET)).containsExactly(HELLO_GREET);
        assertThat(facts.overrides(COMMIT, HELLO_GREET)).containsExactly(GREET);
        assertThat(facts.overrides(COMMIT, HELPER)).isEmpty();
    }

    @Test
    void findsTheMainEntryPoint() {
        assertThat(facts.entryPoints(COMMIT))
                .extracting(EntryPointFact::symbol, EntryPointFact::kind)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(MAIN, EntryPointKind.MAIN));
    }
}
