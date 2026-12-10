package dev.joao.skeptic.overlay.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link InMemoryGit#resolve} takes {@code <rev>^{commit}} as {@code git rev-parse} does (FIX-27): every object it
 * holds is a commit, so the suffix peels to the same commit. The overlay reader resolves each module's
 * {@code sourceHash} that way (OVL1-7), and its tests no longer need a proxy for it.
 */
class InMemoryGitCommitSuffixTest {

    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("README.md", "# Repo\n"))
            .ref("96c6d8484715281fdbe6dd51828350e4a113ae41", "base")
            .build());

    @Test
    void theCommitSuffixPeelsToTheSameCommit() {
        String hex = git.sha("base").hex();

        assertThat(git.resolve(hex + "^{commit}")).contains(git.sha("base"));
        assertThat(git.resolve("96c6d8484715281fdbe6dd51828350e4a113ae41^{commit}"))
                .contains(git.sha("base"));
        assertThat(git.resolve(hex + "^{commit}^{commit}")).contains(git.sha("base"));
    }

    @Test
    void anUnknownRevisionOrAnotherSuffixDoesNotResolve() {
        assertThat(git.resolve("0".repeat(40) + "^{commit}")).isEmpty();
        assertThat(git.resolve("^{commit}")).isEmpty();
        assertThat(git.resolve(git.sha("base").hex() + "^{tree}")).isEmpty();
        assertThat(git.resolve(git.sha("base").hex() + "^{commit")).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> git.resolve("--all^{commit}"));
    }
}
