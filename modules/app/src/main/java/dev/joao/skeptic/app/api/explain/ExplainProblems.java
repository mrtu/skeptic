package dev.joao.skeptic.app.api.explain;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * {@link ApiProblems} for the explanation endpoints (AI-9): every error an RFC 9457 problem with the code a client acts
 * on, anything unexpected a bare 500.
 */
@RestControllerAdvice(basePackageClasses = ExplainProblems.class)
public class ExplainProblems extends ApiProblems {
    /** The PR was never synced (404). */
    public static final String PR_NOT_SYNCED = "PR_NOT_SYNCED";

    /** The PR's latest synced head has no plan to explain (404). */
    public static final String PLAN_NOT_FOUND = "PLAN_NOT_FOUND";

    /** The plan has no stories (409). */
    public static final String NO_STORIES = "NO_STORIES";

    /** The pre-flight gate is closed (409). */
    public static final String PREFLIGHT_NOT_PASSED = "PREFLIGHT_NOT_PASSED";

    /** Nothing remains under the PR head's cap (409). */
    public static final String BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";

    /** The PR has no explanation yet (404). */
    public static final String EXPLANATION_NOT_FOUND = "EXPLANATION_NOT_FOUND";

    static ErrorResponseException coded(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty(CODE, code);
        return new ErrorResponseException(status, problem, null);
    }
}
