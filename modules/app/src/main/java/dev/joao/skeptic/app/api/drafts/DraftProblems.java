package dev.joao.skeptic.app.api.drafts;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.findings.draft.ReviewDraft;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** {@link ApiProblems} for the draft endpoints: every error an RFC 9457 problem, anything unexpected a bare 500. */
@RestControllerAdvice(basePackageClasses = DraftProblems.class)
public class DraftProblems extends ApiProblems {

    /** The draft was saved since it was read (409). The problem's {@code draft} holds the current one. */
    public static final String DRAFT_CONFLICT = "DRAFT_CONFLICT";

    /** The contract's {@code Problem.errors}. */
    static final String ERRORS = "errors";

    /** The contract's {@code DraftConflict.draft}. */
    static final String DRAFT = "draft";

    static ErrorResponseException conflict(ReviewDraft current) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "The draft was saved since it was read: version " + current.version() + " now");
        problem.setProperty(CODE, DRAFT_CONFLICT);
        problem.setProperty(DRAFT, DraftJson.of(current));
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    static ErrorResponseException invalid(List<String> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "The draft was not saved: " + errors.size() + " problem(s)");
        problem.setProperty(ERRORS, List.copyOf(errors));
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }
}
