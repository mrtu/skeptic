package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Indexes {@code fixtures/minispring} and checks it against {@code expected.json} and the fixture's documented
 * examples. {@code expected.json} writes ids with simple parameter names and {@code <init>} for constructors, so ids
 * are compared through {@link #normalise}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MinispringIndexTest {

    private static final CommitSha COMMIT = IndexFixture.sha('a');
    private static final String P = "io.example.polymon.";

    private IndexFixture fixture;
    private SqliteCodeFacts facts;
    private IndexReport report;
    private JsonNode expected;
    private Path minispring;

    @BeforeAll
    void indexMinispring(@TempDir Path temp) throws IOException {
        minispring = IndexFixture.repoRoot().resolve("fixtures/minispring");
        expected = JsonMapper.builder().build().readTree(Files.readString(minispring.resolve("expected.json")));
        fixture = new IndexFixture(temp);
        report = fixture.jdkOnly().index(COMMIT, minispring);
        facts = fixture.facts();
    }

    @AfterAll
    void close() {
        fixture.close();
    }

    @Test
    void indexesEveryJavaFileWithFullResolution() throws IOException {
        long javaFiles;
        try (Stream<Path> files = Files.walk(minispring)) {
            javaFiles = files.filter(f -> f.toString().endsWith(".java")).count();
        }
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(report.files()).isEqualTo((int) javaFiles);
        assertThat(report.compileErrors()).isZero();
        assertThat(report.callSites()).isPositive();
        assertThat(report.resolutionRate()).isEqualTo(1.0);
        assertThat(report.unresolvedTypes()).isEmpty();
        assertThat(report.generatedFiles()).isZero();
    }

    @Test
    void storesTheCallEdgesOfExpectedJson() {
        List<String> edges;
        try (Stream<ReferenceFact> references = facts.references(COMMIT)) {
            edges = references
                    .filter(r -> r.confidence() == Confidence.RESOLVED)
                    .map(r -> normalise(r.from()) + " -> " + normalise(r.target()) + " " + r.kind())
                    .toList();
        }
        List<String> wanted = new ArrayList<>();
        for (JsonNode edge : expected.path("call_edges")) {
            wanted.add(edge.path("caller").asString() + " -> "
                    + edge.path("callee").asString() + " "
                    + kind(edge.path("kind").asString()));
        }
        assertThat(wanted).hasSize(4);
        assertThat(edges).containsAll(wanted);
    }

    @Test
    void interfaceDispatchTargetsTheInterfaceMethodWhoseOverridesAreStored() {
        SymbolId load = SymbolId.of(P + "interfaces.DataSource#load(long)");
        assertThat(facts.overriddenBy(COMMIT, load))
                .containsExactlyInAnyOrder(
                        SymbolId.of(P + "interfaces.DatabaseDataSource#load(long)"),
                        SymbolId.of(P + "interfaces.CacheDataSource#load(long)"));
        assertThat(facts.referencesTo(COMMIT, load))
                .extracting(ReferenceFact::from, ReferenceFact::kind, ReferenceFact::line)
                .containsExactly(tuple(
                        SymbolId.of(P + "interfaces.DataSourceUser#useDataSource(" + P + "interfaces.DataSource,long)"),
                        ReferenceKind.CALL,
                        8));
    }

    @Test
    void declaresEveryEntryPointSymbolOfExpectedJson() {
        Set<String> methods;
        try (Stream<SymbolFact> symbols = facts.symbols(COMMIT)) {
            methods = symbols.filter(s -> s.kind() == SymbolKind.METHOD)
                    .map(s -> normalise(s.id()))
                    .collect(Collectors.toSet());
        }
        List<String> wanted = new ArrayList<>();
        expected.path("entry_points").forEach(e -> wanted.add(e.path("symbol").asString()));
        assertThat(wanted).hasSize(21);
        assertThat(methods).containsAll(wanted);
    }

    @Test
    void findsExactlyTheMainEntryPointsOfExpectedJson() {
        List<String> mains = new ArrayList<>();
        expected.path("entry_points").forEach(e -> {
            if (e.path("kind").asString().equals("main")) {
                mains.add(e.path("symbol").asString());
            }
        });
        // The other kinds are IDX-2's
        assertThat(facts.entryPoints(COMMIT))
                .extracting(e -> normalise(e.symbol()), EntryPointFact::kind)
                .containsExactlyElementsOf(
                        mains.stream().map(m -> tuple(m, EntryPointKind.MAIN)).toList());
        assertThat(facts.entryPoints(COMMIT))
                .extracting(EntryPointFact::displayName)
                .containsExactly("Main Main");
    }

    @Test
    void numbersLambdasInSourceOrderWithinTheirMethod() {
        String start = P + "background.ScheduledTasks#start()";
        assertThat(facts.referencesFrom(COMMIT, SymbolId.of(start)))
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_LAMBDA)
                .extracting(r -> r.target().value(), ReferenceFact::line)
                .containsExactly(tuple(start + "$lambda1", 17), tuple(start + "$lambda2", 23));
        assertThat(facts.referencesFrom(COMMIT, SymbolId.of(start + "$lambda1")))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(r -> r.target().value())
                .contains(P + "background.ScheduledTasks#processQueue()");
        assertThat(facts.referencesFrom(COMMIT, SymbolId.of(start + "$lambda2")))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(r -> r.target().value())
                .contains(P + "background.ScheduledTasks#monitorSystem()");
    }

    @Test
    void namesAnonymousClassesByBinaryNameAndLinksThemToTheirMethod() {
        String anonymous = P + "anonymous.AnonymousExample$1";
        SymbolFact type = facts.symbol(COMMIT, SymbolId.of(anonymous)).orElseThrow();
        assertThat(type.kind()).isEqualTo(SymbolKind.ANONYMOUS_CLASS);
        assertThat(type.location().lines().start()).isEqualTo(9);
        assertThat(type.enclosing()).contains(SymbolId.of(P + "anonymous.AnonymousExample#createComparator()"));
        assertThat(facts.referencesFrom(COMMIT, SymbolId.of(P + "anonymous.AnonymousExample#createComparator()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_CLASS)
                .extracting(r -> r.target().value(), ReferenceFact::line, ReferenceFact::column)
                .containsExactly(tuple(anonymous, 9, 16));
        SymbolId compare = SymbolId.of(anonymous + "#compare(java.lang.String,java.lang.String)");
        assertThat(facts.symbol(COMMIT, compare)).isPresent();
        assertThat(facts.overrides(COMMIT, compare))
                .containsExactly(SymbolId.of("java.util.Comparator#compare(java.lang.Object,java.lang.Object)"));
    }

    @Test
    void namesNestedTypesWithDollarsAndErasesGenericParameters() {
        String repository = P + "generics.GenericRepository";
        SymbolFact iterator = facts.symbol(COMMIT, SymbolId.of(repository + "$QueryBuilder$ResultIterator"))
                .orElseThrow();
        assertThat(iterator.enclosing()).contains(SymbolId.of(repository + "$QueryBuilder"));
        assertThat(iterator.location().path()).isEqualTo(RepoPath.of("polymon/generics/GenericRepository.java"));
        // <R extends T> with T extends Entity erases to Entity, and T alone to Entity too
        assertThat(facts.symbol(COMMIT, SymbolId.of(repository + "#save(" + P + "generics.Entity)")))
                .isPresent();
        assertThat(facts.symbol(COMMIT, SymbolId.of(repository + "#delete(" + P + "generics.Entity)")))
                .isPresent();
        assertThat(facts.symbol(COMMIT, SymbolId.of(repository + "$QueryBuilder#QueryBuilder(java.lang.Class)")))
                .hasValueSatisfying(c -> {
                    assertThat(c.kind()).isEqualTo(SymbolKind.CONSTRUCTOR);
                    assertThat(c.name()).isEqualTo("<init>");
                });
    }

    @Test
    void keepsOverloadsApart() {
        String calculator = P + "overloads.Calculator#add";
        assertThat(Stream.of("(int,int)", "(double,double)", "(int,int,int)")
                        .map(params -> facts.symbol(COMMIT, SymbolId.of(calculator + params))))
                .allSatisfy(s -> assertThat(s).isPresent());
    }

    @Test
    void recordsTypeUsesAndFieldAccess() {
        SymbolId constructor = SymbolId.of(
                P + "model.ExperimentCompilable#ExperimentCompilable(long," + "java.lang.String,java.lang.String)");
        assertThat(facts.referencesFrom(COMMIT, constructor))
                .filteredOn(r -> r.kind() == ReferenceKind.FIELD_ACCESS)
                .extracting(r -> r.target().value())
                .containsExactly(
                        P + "model.ExperimentCompilable#id",
                        P + "model.ExperimentCompilable#name",
                        P + "model.ExperimentCompilable#description");
        assertThat(facts.referencesTo(COMMIT, SymbolId.of(P + "model.ExperimentCompilable")))
                .filteredOn(r -> r.kind() == ReferenceKind.TYPE_USE)
                .extracting(r -> r.path().value())
                .contains("polymon/interfaces/DataSourceUser.java", "polymon/rest/ExperimentController.java");
    }

    @Test
    void recordsAnnotationsAndJavadoc() {
        SymbolFact handler = facts.symbol(COMMIT, SymbolId.of(P + "handlers.graphql.ExperimentHandler"))
                .orElseThrow();
        assertThat(handler.javadoc())
                .hasValueSatisfying(
                        doc -> assertThat(doc).startsWith("/**").contains("GraphQL handler for Experiment"));
        assertThat(handler.location().lines().start()).isEqualTo(6);
        assertThat(handler.signature()).isEqualTo("public class ExperimentHandler");
        SymbolFact cleanup = facts.symbol(COMMIT, SymbolId.of(P + "background.ScheduledTasks#scheduledCleanup()"))
                .orElseThrow();
        assertThat(cleanup.annotations()).containsExactly("io.example.third_party.spring.Scheduled");
        assertThat(cleanup.modifiers()).containsExactly("public");
        assertThat(cleanup.signature()).isEqualTo("public void scheduledCleanup()");
    }

    /** An id in {@code expected.json}'s form: simple parameter names, {@code <init>} for constructors. */
    static String normalise(SymbolId id) {
        if (id.isType()) {
            return id.value();
        }
        String member = id.member();
        int paren = member.indexOf('(');
        if (paren < 0) {
            return id.value();
        }
        String name = member.substring(0, paren);
        String typeName = id.typeName();
        String simpleType = typeName.substring(Math.max(typeName.lastIndexOf('.'), typeName.lastIndexOf('$')) + 1);
        if (name.equals(simpleType)) {
            name = "<init>";
        }
        String params = member.substring(paren + 1, member.indexOf(')', paren));
        String simpleParams = params.isEmpty()
                ? ""
                : Stream.of(params.split(","))
                        .map(p -> p.substring(p.lastIndexOf('.') + 1).replace('$', '.'))
                        .collect(Collectors.joining(","));
        return typeName + "#" + name + "(" + simpleParams + ")" + member.substring(member.indexOf(')', paren) + 1);
    }

    private static ReferenceKind kind(String expectedKind) {
        return Map.of(
                        "method_reference", ReferenceKind.METHOD_REF,
                        "constructor", ReferenceKind.CONSTRUCTOR_CALL,
                        "interface_dispatch", ReferenceKind.CALL)
                .get(expectedKind);
    }
}
