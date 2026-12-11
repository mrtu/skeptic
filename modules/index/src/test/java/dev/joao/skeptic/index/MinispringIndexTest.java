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
import dev.joao.skeptic.index.entry.EntryPointCheck;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Indexes {@code fixtures/minispring} and checks it against every section of {@code expected.json}: entry point
 * symbols, call edges, the documented examples and the compilation note. Ids are compared exactly as DESIGN §9.3
 * writes them.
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
                    .map(r -> r.from().value() + " -> " + r.target().value() + " " + r.kind())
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
        Map<String, SymbolKind> declared;
        try (Stream<SymbolFact> symbols = facts.symbols(COMMIT)) {
            declared = symbols.collect(Collectors.toMap(s -> s.id().value(), SymbolFact::kind));
        }
        Set<String> wanted = new TreeSet<>();
        expected.path("entry_points").forEach(e -> wanted.add(e.path("symbol").asString()));
        assertThat(wanted).hasSize(41);
        assertThat(declared).containsKeys(wanted.toArray(String[]::new));
        assertThat(wanted).allSatisfy(id -> assertThat(declared.get(id)).isIn(SymbolKind.METHOD, SymbolKind.LAMBDA));
    }

    @Test
    void findsEveryEntryPointOfExpectedJsonAndNothingElse() {
        List<EntryPointFact> wanted = new ArrayList<>();
        for (JsonNode e : expected.path("entry_points")) {
            Map<String, String> detail = new TreeMap<>();
            e.path("detail")
                    .properties()
                    .forEach(d -> detail.put(d.getKey(), d.getValue().asString()));
            wanted.add(new EntryPointFact(
                    SymbolId.of(e.path("symbol").asString()),
                    EntryPointKind.valueOf(e.path("kind").asString()),
                    e.path("display_name").asString(),
                    e.path("cross_cutting").asBoolean(),
                    detail));
        }
        assertThat(wanted).hasSize(43);

        List<EntryPointFact> found = facts.entryPoints(COMMIT);

        assertThat(found).containsExactlyInAnyOrderElementsOf(wanted);
        assertThat(found)
                .extracting(EntryPointFact::kind)
                .as("at least one entry point of each kind")
                .containsAll(List.of(EntryPointKind.values()));
    }

    @Test
    void theSchemaCheckReportsExactlyThePlantedMismatches() {
        JsonNode check = expected.path("schema_check");
        EntryPointCheck found = fixture.store().entryPointCheck(COMMIT).orElseThrow();

        assertThat(found.schemaFiles()).isEqualTo(check.path("schema_files").asInt());
        List<String> matched = new ArrayList<>();
        check.path("matched").forEach(m -> matched.add(m.asString()));
        assertThat(found.matched()).extracting(f -> f.type() + "." + f.field()).containsExactlyElementsOf(matched);
        assertThat(found.withoutResolver())
                .extracting(f -> f.type() + "." + f.field(), EntryPointCheck.CheckedField::at)
                .containsExactlyElementsOf(planted(check.path("without_resolver")));
        assertThat(found.withoutSchemaField())
                .extracting(f -> f.type() + "." + f.field(), EntryPointCheck.CheckedField::at)
                .containsExactlyElementsOf(planted(check.path("without_schema_field")));
        assertThat(found.matched())
                .filteredOn(f -> f.field().equals("experiment"))
                .extracting(EntryPointCheck.CheckedField::resolver)
                .containsExactly(Optional.of(SymbolId.of(P + "handlers.graphql.ExperimentHandler#getExperiment(" + P
                        + "handlers.graphql.DataFetcherContext)")));
        assertThat(report.entryPointCheck()).contains(found.summary());
        assertThat(report.entryPointCheck().orElseThrow().matched()).isEqualTo(matched.size());
    }

    private static List<Tuple> planted(JsonNode fields) {
        List<Tuple> planted = new ArrayList<>();
        fields.forEach(
                f -> planted.add(tuple(f.path("field").asString(), f.path("at").asString())));
        return planted;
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

    @Test
    void compilesAsTheCompilationSectionSays(@TempDir Path out) throws IOException {
        JsonNode compilation = expected.path("compilation");
        List<String> excluded = new ArrayList<>();
        compilation.path("excluded_files").forEach(f -> excluded.add(f.asString()));
        for (String file : excluded) {
            assertThat(minispring.resolve(file)).as("excluded file").isRegularFile();
        }
        assertThat(compilation.path("command").asString()).contains("--release 21");
        List<String> arguments = new ArrayList<>(List.of("--release", "21", "-proc:none", "-d", out.toString()));
        try (Stream<Path> files = Files.walk(minispring)) {
            files.filter(f -> f.toString().endsWith(".java"))
                    .filter(f -> !excluded.contains(
                            minispring.relativize(f).toString().replace('\\', '/')))
                    .map(Path::toString)
                    .sorted()
                    .forEach(arguments::add);
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        java.io.ByteArrayOutputStream errors = new java.io.ByteArrayOutputStream();

        int exit = javac.run(null, null, errors, arguments.toArray(String[]::new));

        assertThat(exit)
                .as(errors.toString(java.nio.charset.StandardCharsets.UTF_8))
                .isZero();
        // The index sees the same: every file binds without errors
        assertThat(report.compileErrors()).isZero();
    }

    /** {@code File.java}, {@code File.java:12} or {@code File.java:12-20}, then anything. */
    private static final Pattern EXAMPLE = Pattern.compile("([\\w$]+\\.java)(?::(\\d+)(?:-(\\d+))?)?.*");

    @Test
    void everyExampleOfExpectedJsonIsWhereItSays() throws IOException {
        Map<String, Path> byName = new HashMap<>();
        try (Stream<Path> files = Files.walk(minispring)) {
            files.filter(f -> f.toString().endsWith(".java"))
                    .forEach(f -> assertThat(byName.put(f.getFileName().toString(), f))
                            .as("unique file name " + f.getFileName())
                            .isNull());
        }
        Map<String, Predicate<Example>> checks = Map.of(
                "method_reference", e -> e.references().stream().anyMatch(r -> r.kind() == ReferenceKind.METHOD_REF),
                "graphql_wiring_with_sync",
                        e -> e.references().stream().anyMatch(r -> r.kind() == ReferenceKind.METHOD_REF),
                "anonymous_class", e -> e.symbols().stream().anyMatch(s -> s.kind() == SymbolKind.ANONYMOUS_CLASS),
                "interface_dispatch",
                        e -> e.references().stream()
                                .anyMatch(r -> r.kind() == ReferenceKind.CALL
                                        && !facts.overriddenBy(COMMIT, r.target())
                                                .isEmpty()),
                "overloads",
                        e -> e.symbols().stream()
                                .filter(s -> s.kind() == SymbolKind.METHOD)
                                .collect(Collectors.groupingBy(SymbolFact::name, Collectors.counting()))
                                .values()
                                .stream()
                                .anyMatch(n -> n > 1),
                "nested_types",
                        e -> e.symbols().stream()
                                .anyMatch(s -> s.kind().isType()
                                        && s.enclosing()
                                                .flatMap(o -> facts.symbol(COMMIT, o))
                                                .filter(o -> o.kind().isType())
                                                .isPresent()),
                "scheduled",
                        e -> e.symbols().stream()
                                .anyMatch(s -> s.annotations().stream().anyMatch(a -> a.endsWith(".Scheduled"))),
                "post_construct",
                        e -> e.symbols().stream()
                                .anyMatch(s -> s.annotations().stream().anyMatch(a -> a.endsWith(".PostConstruct"))),
                "test",
                        e -> e.symbols().stream()
                                .anyMatch(s -> s.annotations().stream().anyMatch(a -> a.endsWith(".Test"))),
                "generics",
                        e -> e.symbols().stream().anyMatch(s -> s.signature().contains("<")));
        int checked = 0;
        for (Map.Entry<String, JsonNode> example : expected.path("examples").properties()) {
            String where = example.getValue().asString();
            Matcher matcher = EXAMPLE.matcher(where);
            assertThat(matcher.matches()).as(example.getKey() + ": " + where).isTrue();
            Path file = byName.get(matcher.group(1));
            assertThat(file).as(example.getKey() + ": " + where).isNotNull();
            int lines = Files.readAllLines(file).size();
            int from = matcher.group(2) == null ? 1 : Integer.parseInt(matcher.group(2));
            int to = matcher.group(3) == null
                    ? (matcher.group(2) == null ? lines : from)
                    : Integer.parseInt(matcher.group(3));
            assertThat(to).as(example.getKey()).isBetween(from, lines);
            RepoPath path = RepoPath.of(minispring.relativize(file).toString().replace('\\', '/'));
            Example found = new Example(
                    facts.symbolsIn(COMMIT, path).stream()
                            .filter(s -> s.location().lines().start() <= to
                                    && s.location().lines().end() >= from)
                            .filter(s -> s.namePosition().line() >= from
                                    && s.namePosition().line() <= to)
                            .toList(),
                    facts.referencesIn(COMMIT, path).stream()
                            .filter(r -> r.line() >= from && r.line() <= to)
                            .toList());
            assertThat(found.symbols().isEmpty() && found.references().isEmpty())
                    .as(example.getKey() + ": nothing indexed at " + where)
                    .isFalse();
            Predicate<Example> check = checks.get(example.getKey());
            if (check != null) {
                assertThat(check.test(found))
                        .as(example.getKey() + " at " + where)
                        .isTrue();
                checked++;
            }
        }
        assertThat(checked).isEqualTo(checks.size());
    }

    /** What the index holds within one example's lines: symbols named there and references made there. */
    private record Example(List<SymbolFact> symbols, List<ReferenceFact> references) {}

    private static ReferenceKind kind(String expectedKind) {
        return Map.of(
                        "method_reference", ReferenceKind.METHOD_REF,
                        "constructor", ReferenceKind.CONSTRUCTOR_CALL,
                        "interface_dispatch", ReferenceKind.CALL)
                .get(expectedKind);
    }
}
