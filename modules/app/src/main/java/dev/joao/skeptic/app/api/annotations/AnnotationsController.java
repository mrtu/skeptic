package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrSnapshot;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/prs/{n}/annotations} ({@code docs/design/code-refs-and-annotations.md} §3.4): every item on code at a
 * synced head, of every kind, resolved against that head. Read-only, loopback, no session header. The kind endpoints
 * stay the place to edit and act.
 *
 * <p>{@code kinds} and {@code sources} are comma lists, {@code paths} is repeated, so a path may hold a comma. An
 * {@code If-None-Match} that matches the page's {@code ETag} answers 304 without reading any provider's annotations.
 */
@RestController
public class AnnotationsController {

    /** The most kinds a query names. */
    static final int KINDS_MAX = 20;

    /** The most sources a query names. */
    static final int SOURCES_MAX = 10;

    /** The most paths a query names. */
    static final int PATHS_MAX = 50;

    private final PrHeads heads;
    private final AnnotationPages pages;

    public AnnotationsController(PrHeads heads, AnnotationPages pages) {
        this.heads = heads;
        this.pages = pages;
    }

    @GetMapping(path = "/api/prs/{n}/annotations", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AnnotationJson.PageJson> annotations(
            @PathVariable("n") String n,
            @RequestParam("head") Optional<String> head,
            @RequestHeader(name = "If-None-Match", required = false) Optional<String> ifNoneMatch,
            HttpServletRequest request) {
        Set<AnnotationKind> kinds = kinds(values(request, "kinds", true));
        Set<AnnotationSource> sources = sources(values(request, "sources", true));
        Set<RepoPath> paths = paths(values(request, "paths", false));
        PrSnapshot snapshot = heads.snapshot(n, head);
        AnnotationPages.Request asked = new AnnotationPages.Request(
                snapshot.pr(), snapshot.head(), snapshot.mergeBase(), kinds, sources, paths);
        String etag = pages.etag(asked);
        if (ifNoneMatch.filter(given -> matches(given, etag)).isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).build();
        }
        return ResponseEntity.ok().eTag(etag).body(AnnotationJson.PageJson.of(pages.page(asked)));
    }

    /** Whether an {@code If-None-Match} names the tag: {@code *}, or one of its comma-separated tags, weak or not. */
    static boolean matches(String header, String etag) {
        if (header.length() > 200) {
            return false;
        }
        return Arrays.stream(header.split(","))
                .map(String::strip)
                .map(t -> t.startsWith("W/") ? t.substring(2) : t)
                .anyMatch(t -> t.equals("*") || t.equals(etag));
    }

    private static List<String> values(HttpServletRequest request, String name, boolean commaList) {
        String[] given = request.getParameterValues(name);
        if (given == null) {
            return List.of();
        }
        if (!commaList) {
            return List.of(given);
        }
        return Arrays.stream(given)
                .flatMap(v -> Arrays.stream(v.split(",", -1)))
                .map(String::strip)
                .toList();
    }

    static Set<AnnotationKind> kinds(List<String> given) {
        if (given.size() > KINDS_MAX) {
            throw ApiProblems.badRequest("At most " + KINDS_MAX + " kinds");
        }
        Set<AnnotationKind> kinds = EnumSet.noneOf(AnnotationKind.class);
        for (String key : given) {
            kinds.add(AnnotationKind.ofKey(key)
                    .orElseThrow(() -> ApiProblems.badRequest("Not an annotation kind: " + cut(key))));
        }
        return kinds;
    }

    static Set<AnnotationSource> sources(List<String> given) {
        if (given.size() > SOURCES_MAX) {
            throw ApiProblems.badRequest("At most " + SOURCES_MAX + " sources");
        }
        Set<AnnotationSource> sources = EnumSet.noneOf(AnnotationSource.class);
        for (String name : given) {
            sources.add(Arrays.stream(AnnotationSource.values())
                    .filter(s -> s.name().equals(name))
                    .findFirst()
                    .orElseThrow(() -> ApiProblems.badRequest("Not an annotation source: " + cut(name))));
        }
        return sources;
    }

    static Set<RepoPath> paths(List<String> given) {
        if (given.size() > PATHS_MAX) {
            throw ApiProblems.badRequest("At most " + PATHS_MAX + " paths");
        }
        Set<RepoPath> paths = new LinkedHashSet<>();
        for (String path : given) {
            paths.add(PrHeads.repoPath(path));
        }
        return paths;
    }

    /** At most 40 characters of a value the client sent, for a problem's detail. */
    private static String cut(String value) {
        return value.length() <= 40 ? value : value.substring(0, 40) + "…";
    }
}
