package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobType;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Errors of the jobs and PR endpoints as RFC 9457 problem details ({@code application/problem+json}), the
 * contract's {@code Problem} schema. Framework errors (bad parameters, unreadable bodies) take the same form.
 */
@Slf4j
@RestControllerAdvice(basePackages = {"dev.joao.skeptic.app.api.jobs", "dev.joao.skeptic.app.api.prs"})
public class ApiProblems extends ResponseEntityExceptionHandler {

    public static ErrorResponseException notFound(String detail) {
        return problem(HttpStatus.NOT_FOUND, detail);
    }

    public static ErrorResponseException badRequest(String detail) {
        return problem(HttpStatus.BAD_REQUEST, detail);
    }

    public static ErrorResponseException conflict(String detail) {
        return problem(HttpStatus.CONFLICT, detail);
    }

    /** The {@code code} of a problem that clients act on, in the contract's {@code Problem}. */
    public static final String CODE = "code";

    /** No handler runs this job type in this app, so it can't be enqueued: 400 {@code NO_HANDLER}. */
    public static ErrorResponseException noHandler(JobType type) {
        return coded(HttpStatus.BAD_REQUEST, "NO_HANDLER", "No handler for " + type + " jobs yet");
    }

    /** No handler runs this job type, so the job can't resume: 409 {@code NO_HANDLER}. */
    public static ErrorResponseException noHandlerToResume(JobType type) {
        return coded(
                HttpStatus.CONFLICT, "NO_HANDLER", "No handler for " + type + " jobs yet, so the job can't resume");
    }

    private static ErrorResponseException coded(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty(CODE, code);
        return new ErrorResponseException(status, problem, null);
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }

    /** Anything unexpected is a 500 problem without internals. The cause goes to the log. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpected(Exception e, WebRequest request) {
        log.error("Unexpected failure", e);
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected failure");
        return problemResponse(body, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /** Every problem goes out as {@code application/problem+json}, whatever the request accepted. */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            return problemResponse(problem, statusCode);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    private static ResponseEntity<Object> problemResponse(ProblemDetail problem, HttpStatusCode status) {
        // The instance would echo the request path back, which adds nothing for a local client
        problem.setInstance(null);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
