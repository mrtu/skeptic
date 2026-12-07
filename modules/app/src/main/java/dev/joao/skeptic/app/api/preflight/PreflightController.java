package dev.joao.skeptic.app.api.preflight;

import dev.joao.skeptic.ai.canary.PreflightResult;
import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/preflight}: runs the pre-flight canary now and answers with its result, so the user can open the
 * review gate after an install or a CLI upgrade ({@code bin/skeptic preflight}). Takes about a minute. Needs the
 * session token like every other POST.
 *
 * <p>Served only with {@code skeptic.review.preflight-api=true} ({@code ops/install.sh} sets it) until the operation
 * is in {@code contracts/openapi.yaml}: the API coverage test refuses mappings the contract lacks.
 */
@RestController
@ConditionalOnProperty(name = "skeptic.review.preflight-api", havingValue = "true")
public class PreflightController {
    static final String PATH = "/api/preflight";

    private final PreflightService service;

    public PreflightController(PreflightService service) {
        this.service = service;
    }

    @PostMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> run() throws IOException, InterruptedException {
        return switch (service.run()) {
            case PreflightService.Outcome.Ran ran -> ResponseEntity.ok(json(ran.result()));
            case PreflightService.Outcome.Busy busy ->
                problem(HttpStatus.CONFLICT, "Pre-flight already running", "a pre-flight canary is already running");
            case PreflightService.Outcome.Unavailable unavailable ->
                problem(HttpStatus.SERVICE_UNAVAILABLE, "Pre-flight unavailable", unavailable.reason());
        };
    }

    /** The result as the CLI reads it. Check details are Skeptic's own text, never the model's. */
    static Map<String, Object> json(PreflightResult result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("passed", result.passed());
        out.put("cliVersion", result.cliVersion());
        out.put("templateHash", result.templateHash());
        out.put("runStatus", result.runStatus().name());
        out.put("costUsd", result.costUsd());
        out.put("at", result.at().toString());
        List<Map<String, Object>> checks = result.checks().stream()
                .map(c -> {
                    Map<String, Object> check = new LinkedHashMap<>();
                    check.put("name", c.name());
                    check.put("passed", c.passed());
                    check.put("detail", c.detail());
                    return check;
                })
                .toList();
        out.put("checks", checks);
        return out;
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setType(URI.create("about:blank"));
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
