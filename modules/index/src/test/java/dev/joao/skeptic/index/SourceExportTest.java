package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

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
    void writesNothingButJavaWhenThereIsNoLockFile() {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("only", List.of(), Map.of("x/X.java", "class X {}"))
                .build());
        assertThat(SourceExport.export(git, git.sha("only"), temp.resolve("e"))).isEqualTo(1);
        assertThat(temp.resolve("e/maven_install.json")).doesNotExist();
    }
}
