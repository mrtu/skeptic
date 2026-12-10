package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;

/**
 * An overlay surface of kind {@code route} or {@code gql-field}, with the file and line the overlay gives (a schema
 * file for GraphQL). For IDX-2's {@code SurfaceCheck}, which WF-5 feeds. Text is cleaned but untrusted.
 */
public sealed interface OverlaySurface permits OverlaySurface.Route, OverlaySurface.GqlField {
    String module();

    RepoPath file();

    /** 1-based. */
    int line();

    /**
     * A REST route.
     *
     * @param verb the HTTP method in upper case, absent when the overlay does not give one
     * @param path the route, e.g. {@code /api/experiments/{id}}
     */
    record Route(String module, Optional<String> verb, String path, RepoPath file, int line)
            implements OverlaySurface {}

    /**
     * A GraphQL field.
     *
     * @param type the owning type, e.g. {@code Query}
     * @param field the field name
     */
    record GqlField(String module, String type, String field, RepoPath file, int line) implements OverlaySurface {}
}
