package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.graph.ExportScope;
import dev.joao.skeptic.graph.GraphDocument;
import dev.joao.skeptic.graph.GraphExport;
import dev.joao.skeptic.graph.IdsDocument;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The graph export and the id map of one commit under one path (GRF-3, overlay format §4 option B), for the overlay
 * builder: {@code GET /api/code/{sha}/graph?scope=} and {@code GET /api/code/{sha}/ids?scope=}, in the formats
 * {@code skeptic-graph} and {@code skeptic-ids} version 1 that {@code modules/graph/README.md} documents.
 *
 * <p>The commit must be one a synced PR pinned, or one with an index run, as an INDEX job's head must be: the
 * builder exports the commits its modules record, which no PR need pin, and indexes them first with an INDEX job
 * ({@code bin/skeptic export-graph}). Only a {@code READY} index is exported: any other state is a 409
 * {@code INDEX_NOT_READY} naming the state, never an empty export, which would read as "no calls". The state check and
 * the read run in one {@link CodeFacts#snapshot}.
 */
@RestController
@RequestMapping(path = "/api/code/{sha}")
public class GraphExportController {

    /** The problem code of an export asked for a commit whose index is not {@code READY}. */
    static final String INDEX_NOT_READY = "INDEX_NOT_READY";

    /** The longest scope accepted, as a path. */
    static final int MAX_SCOPE_LENGTH = 1024;

    private final PrHeads heads;
    private final CodeFacts facts;
    private final Clock clock;

    public GraphExportController(PrHeads heads, CodeFacts facts, Clock clock) {
        this.heads = heads;
        this.facts = facts;
        this.clock = clock;
    }

    @GetMapping(path = "/graph", produces = MediaType.APPLICATION_JSON_VALUE)
    public void graph(
            @PathVariable("sha") String sha,
            @RequestParam(name = "scope", required = false) Optional<String> scope,
            HttpServletResponse response)
            throws IOException {
        CommitSha commit = exportable(sha);
        ExportScope under = scope(scope);
        Instant at = Instant.now(clock);
        GraphDocument doc = readReady(commit, f -> GraphExport.graph(f, commit, under, at, generatedBy()));
        GraphExport.write(doc, body(response));
    }

    @GetMapping(path = "/ids", produces = MediaType.APPLICATION_JSON_VALUE)
    public void ids(
            @PathVariable("sha") String sha,
            @RequestParam(name = "scope", required = false) Optional<String> scope,
            HttpServletResponse response)
            throws IOException {
        CommitSha commit = exportable(sha);
        ExportScope under = scope(scope);
        Instant at = Instant.now(clock);
        IdsDocument doc = readReady(commit, f -> GraphExport.ids(f, commit, under, at));
        GraphExport.write(doc, body(response));
    }

    /** Runs {@code read} in one snapshot once the commit's index is {@code READY} in it, else a 409. */
    private <T> T readReady(CommitSha commit, Function<CodeFacts, T> read) {
        return facts.snapshot(f -> {
            Optional<IndexStatus> status = f.status(commit);
            if (status.filter(s -> s.state() == IndexStatus.State.READY).isEmpty()) {
                throw notReady(commit, status);
            }
            return read.apply(f);
        });
    }

    private static OutputStream body(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        OutputStream out = response.getOutputStream();
        return out;
    }

    /**
     * The commit, when a synced PR pinned it or the index has a run for it, else a 404: the export reads nothing of a
     * commit the app has not been asked about.
     */
    private CommitSha exportable(String sha) {
        Optional<CommitSha> commit = PrHeads.sha(sha);
        if (commit.isPresent()
                && (heads.isPinned(commit.get()) || facts.status(commit.get()).isPresent())) {
            return commit.get();
        }
        throw ApiProblems.notFound("Not a commit a synced PR pinned or the index has a run for: " + sha);
    }

    static ExportScope scope(Optional<String> scope) {
        String raw = scope.orElse("");
        if (raw.length() > MAX_SCOPE_LENGTH) {
            throw ApiProblems.badRequest("A scope is at most " + MAX_SCOPE_LENGTH + " characters");
        }
        try {
            return ExportScope.parse(raw);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("The scope must be a repository-relative path, without .. or empty segments");
        }
    }

    private static ErrorResponseException notReady(CommitSha commit, Optional<IndexStatus> status) {
        IndexStateJson index = IndexStateJson.of(commit, status);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "The index of " + commit.shortHex() + " is " + index.state()
                        + ", not READY: index it first (an INDEX job), then ask again");
        problem.setProperty("code", INDEX_NOT_READY);
        problem.setProperty("index", index);
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    static String generatedBy() {
        String version = GraphExportController.class.getPackage().getImplementationVersion();
        return "Skeptic " + (version == null ? "dev" : version);
    }
}
