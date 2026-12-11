package dev.joao.skeptic.overlay.read;

import java.util.List;
import java.util.Optional;

/**
 * One overlay module at a viewed commit: what the {@code overlay} MCP tool returns for a module. Untrusted text.
 *
 * @param name the module's directory relative to the repository root, {@code .} for the root module, as the overlay
 *     CLI takes it
 * @param scopePaths the one repository path prefix the module owns, from {@code meta.json} {@code scope.path} or else
 *     its directory, ending in {@code /}, or the empty string for the root module
 * @param sourceHash {@code meta.json} {@code status.sourceHash} as written: the commit the module was last closed at
 * @param reviewedAt {@code meta.json} {@code status.lastReviewedAt} as written
 * @param reviewedBy {@code meta.json} {@code status.lastReviewedBy} as written
 * @param dependencies module directories from {@code deps.json} {@code outbound}
 * @param flags every flag on the module's entries
 * @param openFindings findings whose status is open
 * @param surfaces route and GraphQL field surfaces
 * @param questions questions from {@code meta.json} {@code entryPoints} and the module's hand-written
 *     {@code global-index.yaml}
 * @param symbols how many entries the module's {@code index.json} holds
 */
public record ModuleOverlay(
        String name,
        List<String> scopePaths,
        Optional<String> sourceHash,
        Optional<String> reviewedAt,
        Optional<String> reviewedBy,
        List<String> dependencies,
        List<OverlayFlag> flags,
        List<OverlayFinding> openFindings,
        List<OverlaySurface> surfaces,
        List<OverlayQuestion> questions,
        int symbols) {
    public ModuleOverlay {
        scopePaths = List.copyOf(scopePaths);
        dependencies = List.copyOf(dependencies);
        flags = List.copyOf(flags);
        openFindings = List.copyOf(openFindings);
        surfaces = List.copyOf(surfaces);
        questions = List.copyOf(questions);
    }
}
