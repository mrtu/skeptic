package dev.joao.skeptic.app.api.annotations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

class AnnotationsControllerTest {

    static final String TAG = "\"0123456789abcdef0123456789abcdef\"";

    @Test
    void ifNoneMatchNamesTheTagStarOrOneOfAListWeakOrNot() {
        assertThat(AnnotationsController.matches(TAG, TAG)).isTrue();
        assertThat(AnnotationsController.matches("*", TAG)).isTrue();
        assertThat(AnnotationsController.matches("\"x\", W/" + TAG, TAG)).isTrue();
        assertThat(AnnotationsController.matches("\"x\"", TAG)).isFalse();
        assertThat(AnnotationsController.matches(TAG.replace("\"", ""), TAG))
                .as("unquoted")
                .isFalse();
        assertThat(AnnotationsController.matches(TAG + "," + " ".repeat(200), TAG))
                .as("a header over 200 characters is ignored")
                .isFalse();
    }

    @Test
    void kindsSourcesAndPathsAreParsedAndBounded() {
        assertThat(AnnotationsController.kinds(List.of("finding", "github-thread")))
                .containsExactlyInAnyOrder(AnnotationKind.FINDING, AnnotationKind.GITHUB_THREAD);
        assertThat(AnnotationsController.sources(List.of("GITHUB"))).containsExactly(AnnotationSource.GITHUB);
        assertThat(AnnotationsController.paths(List.of("a/b,c.java"))).containsExactly(RepoPath.of("a/b,c.java"));
        assertThat(AnnotationsController.kinds(List.of())).isEqualTo(Set.of());

        assertThatThrownBy(() -> AnnotationsController.kinds(List.of("FINDING")))
                .isInstanceOf(ErrorResponseException.class);
        assertThatThrownBy(() -> AnnotationsController.sources(List.of("github")))
                .isInstanceOf(ErrorResponseException.class);
        assertThatThrownBy(() -> AnnotationsController.kinds(Collections.nCopies(21, "finding")))
                .isInstanceOf(ErrorResponseException.class);
        assertThat(AnnotationsController.kinds(Collections.nCopies(20, "finding")))
                .hasSize(1);
        assertThatThrownBy(() -> AnnotationsController.sources(Collections.nCopies(11, "AGENT")))
                .isInstanceOf(ErrorResponseException.class);
        assertThat(AnnotationsController.sources(Collections.nCopies(10, "AGENT")))
                .hasSize(1);
        assertThat(AnnotationsController.paths(Collections.nCopies(50, "a.txt")))
                .hasSize(1);
        assertThatThrownBy(() -> AnnotationsController.paths(Collections.nCopies(51, "a.txt")))
                .isInstanceOf(ErrorResponseException.class);
    }
}
