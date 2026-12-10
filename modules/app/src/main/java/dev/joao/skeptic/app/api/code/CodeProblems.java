package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.core.code.IndexBusyException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The code endpoints' answer when every read connection to {@code index.db} stays busy past the read timeout (APP4-1):
 * a 503 problem with code {@code INDEX_BUSY} and {@code Retry-After}, which the UI shows as "busy, try again", never as
 * an empty list and never as the 500 a wait without end used to become.
 */
@Slf4j
// Ahead of WorkspaceProblems, which advises these controllers too and inherits a handler for Exception: the busy
// answer must not depend on scan order (wave M3b review)
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackageClasses = CodeProblems.class)
public class CodeProblems {

    /** The {@code code} of the busy problem, in the contract's {@code Problem}. */
    static final String INDEX_BUSY = "INDEX_BUSY";

    /** Seconds the client waits before it asks again. */
    static final int RETRY_AFTER_SECONDS = 1;

    @ExceptionHandler(IndexBusyException.class)
    ResponseEntity<ProblemDetail> busy(IndexBusyException e) {
        log.info("Code index busy: {}", e.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "The code index is busy with other queries. This is not an empty result: try again shortly.");
        problem.setProperty("code", INDEX_BUSY);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER_SECONDS))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
