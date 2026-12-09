package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * {@link ApiProblems} for the PR workspace endpoints (diff, findings, code), whose packages its own advice does not
 * name: every error is an RFC 9457 problem, and anything unexpected a 500 without internals.
 */
@RestControllerAdvice(
        basePackages = {
            "dev.joao.skeptic.app.api.diff",
            "dev.joao.skeptic.app.api.findings",
            "dev.joao.skeptic.app.api.code"
        })
public class WorkspaceProblems extends ApiProblems {

    /** The contract's {@code Problem.errors}: one line per reason, untrusted text included. */
    public static final String ERRORS = "errors";

    /** The contract's {@code Problem.job}: the job a refusal is about, such as the review that can be resumed. */
    public static final String JOB = "job";

    /** Export refusal codes (contract {@code Problem.code}). */
    public static final String LINT_FAILED = "LINT_FAILED";

    public static final String PR_BUSY = "PR_BUSY";
    public static final String NOTHING_PENDING = "NOTHING_PENDING";
    public static final String EXPORT_REFUSED = "EXPORT_REFUSED";

    /** The linter does not accept a human pass yet, so edits and exports are off (W-1, {@link HumanPassGate}). */
    public static final String HUMAN_PASS_UNSUPPORTED = "HUMAN_PASS_UNSUPPORTED";

    /** The PR head's diff can't be read: too large for {@code git diff}, a timeout or a git failure (503). */
    public static final String DIFF_UNAVAILABLE = "DIFF_UNAVAILABLE";

    /** A problem that lists why, one line per reason. */
    public static ErrorResponseException withErrors(HttpStatus status, String detail, List<String> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty(ERRORS, List.copyOf(errors));
        return new ErrorResponseException(status, problem, null);
    }

    /** A 503 with its {@code code} and reasons: something the app can't give now. */
    public static ErrorResponseException unavailable(String code, String detail, List<String> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail);
        problem.setProperty(CODE, code);
        problem.setProperty(ERRORS, List.copyOf(errors));
        return new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE, problem, null);
    }

    /** A 409 export refusal with its {@code code} and reasons. */
    public static ErrorResponseException refusal(String code, String detail, List<String> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setProperty(CODE, code);
        problem.setProperty(ERRORS, List.copyOf(errors));
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }
}
