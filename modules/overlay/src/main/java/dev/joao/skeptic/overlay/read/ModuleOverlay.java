package dev.joao.skeptic.overlay.read;

import java.util.List;
import java.util.Optional;

/**
 * One overlay module at a viewed commit: what the {@code overlay} MCP tool returns for a module. Untrusted text.
 *
 * @param scopePaths repository path prefixes the module owns, each ending in {@code /}
 * @param sourceHash the module's {@code meta.json} {@code sourceHash} as written
 * @param reviewedAt the module's {@code meta.json} {@code reviewedAt} as written
 * @param dependencies module names from {@code deps.json}
 * @param flags every flag on the module's symbols
 * @param openFindings findings whose status is open
 * @param surfaces route and GraphQL field surfaces
 * @param symbols how many symbol entries the module's {@code index.json} holds
 */
public record ModuleOverlay(
        String name,
        List<String> scopePaths,
        Optional<String> sourceHash,
        Optional<String> reviewedAt,
        List<String> dependencies,
        List<OverlayFlag> flags,
        List<OverlayFinding> openFindings,
        List<OverlaySurface> surfaces,
        int symbols) {
    public ModuleOverlay {
        scopePaths = List.copyOf(scopePaths);
        dependencies = List.copyOf(dependencies);
        flags = List.copyOf(flags);
        openFindings = List.copyOf(openFindings);
        surfaces = List.copyOf(surfaces);
    }
}
