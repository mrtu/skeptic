package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;

/**
 * One {@code index.json} entry as listed, before any join. Untrusted text.
 *
 * @param name as written, with any namespace prefix: what {@code overlay flag} takes
 * @param kind as written, e.g. {@code class}, {@code method}, {@code function}
 * @param file the entry's file as a repository path, resolved against the module's scope path
 * @param joinable whether the name is a Java type or member the join can match to a symbol id
 */
public record OverlayEntry(String module, String name, String kind, Optional<RepoPath> file, boolean joinable) {}
