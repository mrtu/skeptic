package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import dev.joao.skeptic.index.internal.extract.UnitVisitors;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The extension point IDX-2 builds on, and the process entry points it ships with. */
class UnitVisitorTest {

    private static final CommitSha COMMIT = IndexFixture.sha('f');

    @TempDir
    Path temp;

    @Test
    void visitorsSeeEveryBoundSourceUnitAndStoreEntryPointsWithTheirDetail() {
        List<String> seen = new ArrayList<>();
        UnitVisitor tests = context -> {
            seen.add(context.path().value());
            context.unit().accept(new ASTVisitor() {
                @Override
                public boolean visit(MethodDeclaration node) {
                    IMethodBinding binding = node.resolveBinding();
                    if (binding != null && binding.getName().startsWith("test")) {
                        context.sink()
                                .entryPoint(new EntryPointFact(
                                        SymbolId.of(SymbolIds.method(binding).orElseThrow()),
                                        EntryPointKind.TEST,
                                        "Test " + binding.getName() + " at line "
                                                + context.line(node.getName().getStartPosition()),
                                        true,
                                        Map.of(
                                                "column",
                                                String.valueOf(context.column(
                                                        node.getName().getStartPosition())))));
                    }
                    return true;
                }
            });
        };
        try (IndexFixture fixture = new IndexFixture(temp)) {
            List<UnitVisitor> visitors = new ArrayList<>(UnitVisitors.defaults());
            visitors.add(tests);
            JavaIndexer indexer = new JavaIndexer(
                    fixture.database.dataSource(),
                    new ScriptedProcessRunner(),
                    fixture.clock,
                    IndexerConfig.jdkOnly(temp.resolve("work")),
                    visitors);
            indexer.index(
                    COMMIT,
                    fixture.tree(
                            "tree",
                            Map.of(
                                    "t/T.java", "package t;\nclass T {\n  void testOne() {}\n  void other() {}\n}",
                                    "m/M.java",
                                            "package m;\npublic class M { public static void main(String... args) {} }")));

            assertThat(seen).containsExactlyInAnyOrder("t/T.java", "m/M.java");
            assertThat(fixture.facts().entryPoints(COMMIT))
                    .extracting(
                            e -> e.symbol().value(),
                            EntryPointFact::kind,
                            EntryPointFact::displayName,
                            EntryPointFact::crossCutting,
                            EntryPointFact::detail)
                    .containsExactlyInAnyOrder(
                            tuple(
                                    "m.M#main(java.lang.String[])",
                                    EntryPointKind.MAIN,
                                    "Main M",
                                    false,
                                    Map.of("at", "m/M.java:2")),
                            tuple(
                                    "t.T#testOne()",
                                    EntryPointKind.TEST,
                                    "Test testOne at line 3",
                                    true,
                                    Map.of("column", "8")));
        }
    }

    @Test
    void onlyPublicStaticVoidMainOfOneStringArrayIsAProcess() {
        String source = """
                package p;
                public class Mains {
                    public static void main(String[] args) {}
                    static class Nested { public static void main(String... args) {} }
                    static class Private { private static void main(String[] args) {} }
                    static class Instance { public void main(String[] args) {} }
                    static class Returns { public static int main(String[] args) { return 0; } }
                    static class Grid { public static void main(String[][] args) {} }
                    static class Two { public static void main(String[] a, String b) {} }
                    static class Objects { public static void main(Object[] args) {} }
                }
                """;
        try (IndexFixture fixture = new IndexFixture(temp)) {
            fixture.index(COMMIT, Map.of("p/Mains.java", source));
            assertThat(fixture.facts().entryPoints(COMMIT))
                    .extracting(e -> e.symbol().value(), EntryPointFact::displayName)
                    .containsExactly(
                            tuple("p.Mains#main(java.lang.String[])", "Main Mains"),
                            tuple("p.Mains$Nested#main(java.lang.String[])", "Main Nested"));
        }
    }
}
