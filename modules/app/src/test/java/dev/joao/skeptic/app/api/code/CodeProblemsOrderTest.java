package dev.joao.skeptic.app.api.code;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceProblems;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.OrderUtils;

/**
 * Wave M3b review, smaller: {@code CodeProblems} and {@code WorkspaceProblems} both advise the code controllers, and the
 * second inherits a handler for {@code Exception}. The 503 for a busy index held only while {@code CodeProblems} was
 * registered first, which was scan order. Its order pins it.
 */
class CodeProblemsOrderTest {
    @Test
    void theBusyAnswerIsAdvisedAheadOfTheWorkspacesCatchAll() {
        Integer code = OrderUtils.getOrder(CodeProblems.class);
        Integer workspace = OrderUtils.getOrder(WorkspaceProblems.class, Integer.MAX_VALUE);

        assertThat(code).isNotNull();
        assertThat(code).isLessThan(workspace);
    }
}
