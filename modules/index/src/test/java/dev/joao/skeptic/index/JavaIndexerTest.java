package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The run around the bind: classpath, generation, lifecycle and failure. */
class JavaIndexerTest {

    private static final CommitSha ONE = IndexFixture.sha('1');
    private static final CommitSha TWO = IndexFixture.sha('2');
    private static final Path JAVAC = Path.of("/jdk/bin/javac");

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void open() {
        fixture = new IndexFixture(temp);
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private Path cache() throws IOException {
        return Files.createDirectories(temp.resolve("cache"));
    }

    private IndexerConfig config(Path cache, Optional<ImmutablesProcessor> processor) {
        return new IndexerConfig(
                temp.resolve("work"), Optional.of(cache), processor, JAVAC, "21", Duration.ofMinutes(1));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void put(Path cache, String sha, byte[] bytes) throws IOException {
        Files.createDirectories(cache.resolve(sha));
        Files.write(cache.resolve(sha).resolve("file"), bytes);
    }

    @Test
    void bindsAgainstMavenJarsFromTheCacheThatHaveNoExtension() throws Exception {
        Path cache = cache();
        put(cache, "e".repeat(64), libraryJar());
        Map<String, String> sources =
                Map.of("maven_install.json", """
                {"artifacts": {"com.lib:greeting": {"shasums": {"jar": "%s"}, "version": "1.0"},
                               "com.lib:gone": {"shasums": {"jar": "%s"}, "version": "1.0"}}}""".formatted("e".repeat(64), "f".repeat(64)), "app/Use.java", """
                package app;
                class Use {
                    String use() { return new lib.Greeting().hello(); }
                }
                """);
        Path tree = fixture.tree("tree", sources);

        IndexReport withJar = fixture.indexer(config(cache, Optional.empty()), new ScriptedProcessRunner())
                .index(ONE, tree);
        IndexReport withoutJar = fixture.jdkOnly().index(TWO, tree);

        assertThat(withJar.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(withJar.missingArtifacts()).containsExactly("com.lib:gone (sha256 " + "f".repeat(64) + ")");
        assertThat(withJar.compileErrors()).isZero();
        assertThat(calls(ONE, "app.Use#use()"))
                .containsExactly("lib.Greeting#Greeting() RESOLVED", "lib.Greeting#hello() RESOLVED");
        assertThat(withoutJar.compileErrors()).isPositive();
        assertThat(withoutJar.error()).hasValueSatisfying(n -> assertThat(n).contains("No Bazel cache configured"));
        assertThat(calls(TWO, "app.Use#use()")).containsExactly("?#Greeting(0) NAME", "?#hello(0) NAME");
        // A library receiver that doesn't resolve is not counted against own code
        assertThat(withJar.resolutionRate()).isEqualTo(1.0);
        assertThat(withoutJar.resolutionRate()).isZero();
        assertThat(temp.resolve("work")).isEmptyDirectory();
    }

    private List<String> calls(CommitSha commit, String from) {
        return fixture.facts().referencesFrom(commit, SymbolId.of(from)).stream()
                .filter(r -> r.kind() == ReferenceKind.CALL || r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .map(r -> r.target() + " " + r.confidence())
                .toList();
    }

    /** A jar with {@code lib.Greeting}, compiled in process. */
    private byte[] libraryJar() throws IOException {
        Path src = temp.resolve("lib-src/lib/Greeting.java");
        IndexFixture.write(src, "package lib; public class Greeting { public String hello() { return \"hi\"; } }");
        Path classes = Files.createDirectories(temp.resolve("lib-classes"));
        int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), src.toString());
        assertThat(exit).isZero();
        Path jar = temp.resolve("lib.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("lib/Greeting.class"));
            out.write(Files.readAllBytes(classes.resolve("lib/Greeting.class")));
            out.closeEntry();
        }
        return Files.readAllBytes(jar);
    }

    private static final String VALUE = "package io.y;\npublic @interface Value { @interface Immutable {} }\n";
    private static final String FOO = "package io.y;\n@Value.Immutable\ninterface Foo { int size(); }\n";
    private static final String USE = """
            package io.y;
            class UseFoo {
                Foo make() { return ImmutableFoo.builder().size(1).build(); }
            }
            """;
    private static final String GENERATED = """
            package io.y;
            final class ImmutableFoo implements Foo {
                public int size() { return 0; }
                static Builder builder() { return new Builder(); }
                static final class Builder {
                    Builder size(int size) { return this; }
                    ImmutableFoo build() { return new ImmutableFoo(); }
                }
            }
            """;

    private final List<String> javacArguments = new java.util.ArrayList<>();

    /** Plays javac -proc:only by writing {@link #GENERATED} under {@code -s}. */
    private ProcessResult generate(ProcessSpec spec) {
        try {
            List<String> args = Files.readAllLines(Path.of(spec.command().get(1).substring(1))).stream()
                    .map(l -> l.substring(1, l.length() - 1))
                    .toList();
            javacArguments.addAll(args);
            String processorJar = args.get(args.indexOf("-processorpath") + 1);
            javacArguments.add("processor content: " + Files.readString(Path.of(processorJar)));
            Path out = Path.of(args.get(args.indexOf("-s") + 1)).resolve("io/y/ImmutableFoo.java");
            Files.createDirectories(out.getParent());
            Files.writeString(out, GENERATED);
            return ProcessResult.failed(1, "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void generatesImmutablesSourcesWithThePinnedProcessorAndBindsAgainstThem() throws Exception {
        Path cache = cache();
        byte[] processorJar = "processor".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sha = sha256(processorJar);
        put(cache, sha, processorJar);
        ImmutablesProcessor processor = new ImmutablesProcessor("org.immutables:value", "9.9", sha);
        ScriptedProcessRunner javac =
                new ScriptedProcessRunner().on(ScriptedProcessRunner.cmd(JAVAC.toString()), this::generate);
        Path tree = fixture.tree("tree", Map.of("y/Value.java", VALUE, "y/Foo.java", FOO, "y/UseFoo.java", USE));

        IndexReport report =
                fixture.indexer(config(cache, Optional.of(processor)), javac).index(ONE, tree);

        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.generatedFiles()).isEqualTo(1);
        assertThat(report.files()).isEqualTo(3);
        assertThat(report.compileErrors()).isZero();
        assertThat(calls(ONE, "io.y.UseFoo#make()"))
                .containsExactly(
                        "io.y.ImmutableFoo#builder() RESOLVED",
                        "io.y.ImmutableFoo$Builder#size(int) RESOLVED",
                        "io.y.ImmutableFoo$Builder#build() RESOLVED");
        // Generated declarations are bound but not stored: they are not files of the commit
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("io.y.ImmutableFoo")))
                .isEmpty();
        assertThat(fixture.facts().overriddenBy(ONE, SymbolId.of("io.y.Foo#size()")))
                .isEmpty();
        // The processor is the pinned jar from the cache, linked with a .jar name
        assertThat(javac.calls()).hasSize(1);
        assertThat(javacArguments).contains("processor content: processor", "--release", "21");
        assertThat(javacArguments.get(javacArguments.indexOf("-processorpath") + 1))
                .endsWith("/org.immutables_value-9.9.jar");
        assertThat(javacArguments).anyMatch(a -> a.endsWith("y/Foo.java"));
        assertThat(report.resolutionRate()).isEqualTo(1.0);
    }

    @Test
    void refusesAProcessorJarWhoseContentDoesNotMatchItsSha() throws Exception {
        Path cache = cache();
        String sha = sha256("the real one".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        put(cache, sha, "tampered".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ScriptedProcessRunner javac = new ScriptedProcessRunner();
        Path tree = fixture.tree("tree", Map.of("y/Value.java", VALUE, "y/Foo.java", FOO, "y/UseFoo.java", USE));

        IndexReport report = fixture.indexer(
                        config(cache, Optional.of(new ImmutablesProcessor("org.immutables:value", "1", sha))), javac)
                .index(ONE, tree);

        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(javac.calls()).isEmpty();
        assertThat(report.generatedFiles()).isZero();
        assertThat(report.error())
                .hasValueSatisfying(n -> assertThat(n)
                        .contains("org.immutables:value:1 not in the Bazel cache")
                        .contains("No maven_install.json"));
        assertThat(calls(ONE, "io.y.UseFoo#make()")).first().asString().endsWith("NAME");
    }

    @Test
    void recordsAFailedRunWithItsReasonAndNoFacts() throws IOException {
        Path tree =
                fixture.tree("tree", Map.of("maven_install.json", "{not json", "a/A.java", "package a; class A {}"));

        IndexReport report = fixture.indexer(config(cache(), Optional.empty()), new ScriptedProcessRunner())
                .index(ONE, tree);

        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).hasValueSatisfying(e -> assertThat(e).contains("Malformed"));
        assertThat(report.finishedAt()).isPresent();
        assertThat(fixture.facts().status(ONE))
                .hasValueSatisfying(s -> assertThat(s.state()).isEqualTo(IndexStatus.State.FAILED));
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("a.A"))).isEmpty();
        assertThat(rows("name")).isZero();
        assertThat(temp.resolve("work")).isEmptyDirectory();
    }

    @Test
    void reindexingACommitReplacesItsFacts() {
        fixture.index(ONE, Map.of("a/A.java", "package a; class A { void old() {} }"));
        IndexReport again = fixture.jdkOnly()
                .index(ONE, fixture.tree("second", Map.of("b/B.java", "package b; class B { void fresh() {} }")));

        assertThat(again.files()).isEqualTo(1);
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("a.A#old()"))).isEmpty();
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("b.B#fresh()"))).isPresent();
        assertThat(fixture.store().commits()).containsExactly(ONE);
    }

    @Test
    void keepsIdsStableAcrossCommitsWhileSignaturesAreUnchanged() {
        String before = """
                package s;
                class Stable {
                    void run() { Runnable r = () -> helper(1); }
                    int helper(int x) { return x; }
                }
                """;
        String after = """
                package s;

                import java.util.List;

                /** Moved down and documented. */
                class Stable {
                    List<String> added() { return List.of(); }

                    void run() { Runnable r = () -> helper(1); }

                    int helper(int x) { return x + 1; }
                }
                """;
        fixture.index(ONE, Map.of("s/Stable.java", before));
        fixture.index(TWO, Map.of("other/place/Stable.java", after));

        List<String> ids = List.of("s.Stable", "s.Stable#run()", "s.Stable#run()$lambda1", "s.Stable#helper(int)");
        for (String id : ids) {
            assertThat(fixture.facts().symbol(ONE, SymbolId.of(id))).as(id).isPresent();
            assertThat(fixture.facts().symbol(TWO, SymbolId.of(id))).as(id).isPresent();
        }
        assertThat(fixture.facts().referencesTo(TWO, SymbolId.of("s.Stable#helper(int)")))
                .extracting(ReferenceFact::from, ReferenceFact::line)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(SymbolId.of("s.Stable#run()$lambda1"), 9));
    }

    @Test
    void skipsSymbolicLinksSoATreeCannotPullInOutsideFiles() throws IOException {
        Path outside = temp.resolve("outside/Secret.java");
        IndexFixture.write(outside, "package secret; class Secret { void hidden() {} }");
        Path tree = fixture.tree("tree", Map.of("a/A.java", "package a; class A {}"));
        Files.createSymbolicLink(tree.resolve("a/Secret.java"), outside);
        Files.createSymbolicLink(tree.resolve("linked"), outside.getParent());

        IndexReport report = fixture.jdkOnly().index(ONE, tree);

        assertThat(report.files()).isEqualTo(1);
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("secret.Secret"))).isEmpty();
    }

    @Test
    void recordsTimingAndTheBindHeapPeak() {
        fixture.clock.advance(Duration.ZERO);
        IndexReport report = fixture.index(ONE, Map.of("a/A.java", "package a; class A {}"));
        assertThat(report.heapPeakBytes()).isPresent();
        assertThat(report.heapPeakBytes().getAsLong()).isPositive();
        assertThat(report.duration()).contains(Duration.ZERO);
        assertThat(report.startedAt()).isEqualTo(fixture.clock.instant());
    }

    @Test
    void aWriteFailureFailsTheRunAndLeavesNoRows() {
        fixture.database
                .jdbc()
                .sql(
                        "CREATE TRIGGER no_references BEFORE INSERT ON reference BEGIN SELECT RAISE(ABORT, 'disk full'); END")
                .update();

        IndexReport report =
                fixture.index(ONE, Map.of("a/A.java", "package a; class A { A self = this; void m() { m(); } }"));

        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).hasValueSatisfying(e -> assertThat(e).contains("disk full"));
        assertThat(rows("symbol")).isZero();
        assertThat(rows("name")).isZero();
    }

    @Test
    void failsATreeWithoutJavaFilesSoItNeverReadsAsAnIndexWithNoCallers() throws IOException {
        Path empty = Files.createDirectories(temp.resolve("empty"));
        IndexFixture.write(empty.resolve("README.md"), "no code");
        IndexReport report = fixture.jdkOnly().index(ONE, empty);
        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).hasValueSatisfying(e -> assertThat(e).contains("No .java files"));
        assertThat(report.files()).isZero();
        try (Stream<SymbolFact> symbols = fixture.facts().symbols(ONE)) {
            assertThat(symbols).isEmpty();
        }
    }

    @Test
    void writesMoreRowsThanOneBatch() {
        StringBuilder big = new StringBuilder("package big;\nclass Big {\n");
        for (int i = 0; i < 12_000; i++) {
            big.append("    int f").append(i).append(" = f0;\n");
        }
        big.append("}\n");
        IndexReport report = fixture.index(ONE, Map.of("big/Big.java", big.toString()));
        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        // 12,000 fields and 12,000 field reads, beyond one 20,000-row batch
        assertThat(rows("symbol")).isEqualTo(12_001);
        assertThat(rows("reference")).isEqualTo(12_000);
        assertThat(fixture.facts().referencesTo(ONE, SymbolId.of("big.Big#f0")))
                .hasSize(12_000)
                .allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.RESOLVED));
    }

    private long rows(String table) {
        return fixture.database
                .jdbc()
                .sql("SELECT count(*) FROM " + table)
                .query(Long.class)
                .single();
    }
}
