package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.RepoPath;
import org.junit.jupiter.api.Test;

/** Paths as the overlay writes them, against a module's scope path (overlay format §1.4, §1.5). */
class ModulePathsTest {
    private static final String SCOPE = "polymon/handlers/";

    @Test
    void aPathIsUnderTheScopeUnlessItStartsWithASlash() {
        assertThat(ModulePaths.resolve(SCOPE, "graphql/A.java"))
                .contains(RepoPath.of("polymon/handlers/graphql/A.java"));
        assertThat(ModulePaths.resolve(SCOPE, "./graphql/A.java"))
                .contains(RepoPath.of("polymon/handlers/graphql/A.java"));
        assertThat(ModulePaths.resolve(SCOPE, "././A.java")).contains(RepoPath.of("polymon/handlers/A.java"));
        assertThat(ModulePaths.resolve(SCOPE, "/common/A.java")).contains(RepoPath.of("common/A.java"));
        assertThat(ModulePaths.resolve(SCOPE, "polymon/handlers/A.java"))
                .as("strict: no guess that it was written from the root")
                .contains(RepoPath.of("polymon/handlers/polymon/handlers/A.java"));
        assertThat(ModulePaths.resolve("", "a/B.java")).contains(RepoPath.of("a/B.java"));
    }

    @Test
    void aPathLeavingTheRepositoryIsNone() {
        assertThat(ModulePaths.resolve(SCOPE, "../x/A.java")).isEmpty();
        assertThat(ModulePaths.resolve(SCOPE, "//etc/passwd")).isEmpty();
        assertThat(ModulePaths.resolve("", "")).isEmpty();
        assertThat(ModulePaths.resolve(SCOPE, "a//b")).isEmpty();
    }

    @Test
    void aLoosePathAlreadyUnderTheScopeIsTakenAsIs() {
        assertThat(ModulePaths.resolveLoose(SCOPE, "polymon/handlers/A.java"))
                .contains(RepoPath.of("polymon/handlers/A.java"));
        assertThat(ModulePaths.resolveLoose(SCOPE, "./polymon/handlers/A.java"))
                .contains(RepoPath.of("polymon/handlers/A.java"));
        assertThat(ModulePaths.resolveLoose(SCOPE, "A.java")).contains(RepoPath.of("polymon/handlers/A.java"));
        assertThat(ModulePaths.resolveLoose(SCOPE, "/x/A.java")).contains(RepoPath.of("x/A.java"));
        assertThat(ModulePaths.resolveLoose("", "polymon/A.java")).contains(RepoPath.of("polymon/A.java"));
    }

    @Test
    void aQuestionFileKeepsADirectorysSlash() {
        assertThat(ModulePaths.questionFile(SCOPE, "graphql/")).contains("polymon/handlers/graphql/");
        assertThat(ModulePaths.questionFile(SCOPE, "./graphql/")).contains("polymon/handlers/graphql/");
        assertThat(ModulePaths.questionFile(SCOPE, "polymon/handlers/A.java")).contains("polymon/handlers/A.java");
        assertThat(ModulePaths.questionFile("", "polymon/.ai")).contains("polymon/.ai");
        assertThat(ModulePaths.questionFile(SCOPE, "../")).isEmpty();
    }

    @Test
    void aScopePathEndsInASlashAndTheRootIsEmpty() {
        assertThat(ModulePaths.scope("polymon/handlers")).contains("polymon/handlers/");
        assertThat(ModulePaths.scope("polymon/handlers//")).contains("polymon/handlers/");
        assertThat(ModulePaths.scope("./polymon")).contains("polymon/");
        assertThat(ModulePaths.scope(" polymon ")).contains("polymon/");
        assertThat(ModulePaths.scope(".")).contains("");
        assertThat(ModulePaths.scope("")).contains("");
        assertThat(ModulePaths.scope("./")).contains("");
        assertThat(ModulePaths.scope("/etc")).isEmpty();
        assertThat(ModulePaths.scope("../out")).isEmpty();
        assertThat(ModulePaths.scope("a/../b")).isEmpty();
    }
}
