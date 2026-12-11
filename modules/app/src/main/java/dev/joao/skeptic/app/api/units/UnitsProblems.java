package dev.joao.skeptic.app.api.units;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.jobs.Job;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** {@link ApiProblems} for the plan endpoint: every error an RFC 9457 problem, anything unexpected a bare 500. */
@RestControllerAdvice(basePackageClasses = UnitsProblems.class)
public class UnitsProblems extends ApiProblems {

    /** The PR was never synced (404). */
    public static final String PR_NOT_SYNCED = "PR_NOT_SYNCED";

    /** No head up to the one asked for has a plan (404). The problem's {@code analyse} names the latest ANALYSE job. */
    public static final String PLAN_NOT_FOUND = "PLAN_NOT_FOUND";

    /** The contract's {@code PlanNotFound.analyse}. */
    static final String ANALYSE = "analyse";

    static ErrorResponseException prNotSynced(String n) {
        return coded(PR_NOT_SYNCED, "PR " + n + " is not synced");
    }

    static ErrorResponseException planNotFound(String detail, Optional<Job> analyse) {
        ErrorResponseException e = coded(PLAN_NOT_FOUND, detail);
        analyse.ifPresent(job -> e.getBody().setProperty(ANALYSE, state(job)));
        return e;
    }

    /** The contract's {@code AnalyseJobState}. */
    private static Map<String, Object> state(Job job) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("id", job.id().value());
        state.put("status", job.status().name());
        job.headSha().ifPresent(h -> state.put("head", h));
        job.error().ifPresent(e -> state.put("error", e));
        return state;
    }

    private static ErrorResponseException coded(String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, detail);
        problem.setProperty(CODE, code);
        return new ErrorResponseException(HttpStatus.NOT_FOUND, problem, null);
    }
}
