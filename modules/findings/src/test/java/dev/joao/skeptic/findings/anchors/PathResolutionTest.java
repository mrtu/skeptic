package dev.joao.skeptic.findings.anchors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Basename and suffix resolution within the PR's changed files. */
class PathResolutionTest {
    private static final RepoPath CORE = RepoPath.of("src/core/Calculator.java");
    private static final RepoPath UTIL = RepoPath.of("src/util/Calculator.java");
    private static final RepoPath USER = RepoPath.of("src/model/User.java");
    private static final List<RepoPath> CHANGED = List.of(UTIL, CORE, USER);

    @Test
    void uniqueBasename() {
        assertThat(PathResolution.within("User.java", CHANGED)).isEqualTo(new PathResolution.Resolved(USER));
    }

    @Test
    void ambiguousBasenameListsSortedCandidates() {
        assertThat(PathResolution.within("Calculator.java", CHANGED))
                .isEqualTo(new PathResolution.Ambiguous(List.of(CORE, UTIL)));
    }

    @Test
    void absentBasename() {
        assertThat(PathResolution.within("Missing.java", CHANGED)).isEqualTo(new PathResolution.Absent());
    }

    @Test
    void suffixDisambiguates() {
        assertThat(PathResolution.within("core/Calculator.java", CHANGED)).isEqualTo(new PathResolution.Resolved(CORE));
    }

    @Test
    void fullPath() {
        assertThat(PathResolution.within("src/util/Calculator.java", CHANGED))
                .isEqualTo(new PathResolution.Resolved(UTIL));
        assertThat(PathResolution.within("./src/util/Calculator.java", CHANGED))
                .isEqualTo(new PathResolution.Resolved(UTIL));
    }

    @Test
    void matchesWholeSegmentsOnly() {
        assertThat(PathResolution.within("ser.java", CHANGED)).isEqualTo(new PathResolution.Absent());
        assertThat(PathResolution.within("del/User.java", CHANGED)).isEqualTo(new PathResolution.Absent());
    }

    @Test
    void exactMatchWinsOverSuffixMatches() {
        RepoPath top = RepoPath.of("Calculator.java");
        assertThat(PathResolution.within("Calculator.java", List.of(CORE, top, UTIL)))
                .isEqualTo(new PathResolution.Resolved(top));
    }

    @Test
    void ambiguousNeedsTwoCandidates() {
        assertThatThrownBy(() -> new PathResolution.Ambiguous(List.of(CORE)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
