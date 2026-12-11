package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceExportTest {

    @TempDir
    Path temp;

    @Test
    void writesJavaFilesAndTheLockFileOfACommitThenIndexesThem() throws IOException {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit(
                        "base",
                        List.of(),
                        Map.of(
                                "polymon/a/A.java", "package io.a; class A { void m() {} }",
                                "B.java", "package io.b; class B {}",
                                "maven_install.json", "{\"artifacts\": {}}",
                                "firewatch/app.ts", "export {}",
                                "README.md", "readme"))
                .build());
        CommitSha base = git.sha("base");
        Path dir = temp.resolve("export");

        assertThat(SourceExport.export(git, base, dir)).isEqualTo(3);

        try (Stream<Path> files = Files.walk(dir)) {
            assertThat(files.filter(Files::isRegularFile)
                            .map(f -> dir.relativize(f).toString()))
                    .containsExactlyInAnyOrder("polymon/a/A.java", "B.java", "maven_install.json");
        }
        assertThat(Files.readString(dir.resolve("polymon/a/A.java")))
                .isEqualTo("package io.a; class A { void m() {} }");

        try (IndexFixture fixture = new IndexFixture(temp)) {
            IndexReport report = fixture.jdkOnly().index(base, dir);
            assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
            assertThat(report.files()).isEqualTo(2);
            assertThat(fixture.facts().symbol(base, SymbolId.of("io.a.A#m()"))).isPresent();
        }
    }

    @Test
    void failsWhenTheListingHasNoJavaFilesRatherThanExportingAnEmptyTree() {
        // RealGitObjects.files answers an empty list when git ls-tree fails or times out
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("none", List.of(), Map.of("maven_install.json", "{\"artifacts\": {}}"))
                .build());
        Path dir = temp.resolve("none");
        assertThatThrownBy(() -> SourceExport.export(git, git.sha("none"), dir))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No .java files");
        assertThat(dir.resolve("maven_install.json")).doesNotExist();
    }

    @Test
    void writesTheSchemaFilesTheEntryPointCheckReads() throws IOException {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit(
                        "schema",
                        List.of(),
                        Map.of(
                                "x/X.java", "class X {}",
                                "api/schema/query.graphqls", "type Query { a: Int }",
                                "api/schema/other.graphql", "type Query { b: Int }",
                                "api/schema/notes.txt", "type Query { c: Int }"))
                .build());
        Path dir = temp.resolve("s");

        assertThat(SourceExport.export(git, git.sha("schema"), dir)).isEqualTo(3);

        assertThat(Files.readString(dir.resolve("api/schema/query.graphqls"))).isEqualTo("type Query { a: Int }");
        assertThat(Files.readString(dir.resolve("api/schema/other.graphql"))).isEqualTo("type Query { b: Int }");
        assertThat(dir.resolve("api/schema/notes.txt")).doesNotExist();
    }

    @Test
    void writesNothingButJavaWhenThereIsNoLockFile() {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("only", List.of(), Map.of("x/X.java", "class X {}"))
                .build());
        assertThat(SourceExport.export(git, git.sha("only"), temp.resolve("e"))).isEqualTo(1);
        assertThat(temp.resolve("e/maven_install.json")).doesNotExist();
    }
}
