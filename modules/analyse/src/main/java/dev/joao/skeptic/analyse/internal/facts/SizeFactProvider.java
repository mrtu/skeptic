package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Provides size facts by layer: files, lines added and removed. */
public class SizeFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        Map<String, LayerSize> byLayer = new LinkedHashMap<>();
        int totalFiles = 0;
        int totalAdded = 0;
        int totalRemoved = 0;

        for (FileDiff file : context.diff().files()) {
            String layer = extractLayer(file.path());
            LayerSize size = byLayer.computeIfAbsent(layer, k -> new LayerSize(0, 0, 0));
            byLayer.put(
                    layer,
                    new LayerSize(size.files + 1, size.added + file.additions(), size.removed + file.deletions()));

            totalFiles++;
            totalAdded += file.additions();
            totalRemoved += file.deletions();
        }

        List<Fact> facts = new ArrayList<>();

        // Overall size
        facts.add(new Fact(
                "F0",
                FactKind.SIZE,
                FactSource.GIT,
                context.scope().head(),
                totalFiles + " files, +" + totalAdded + " -" + totalRemoved,
                JsonUtil.toJson(Map.of(
                        "files", totalFiles,
                        "added", totalAdded,
                        "removed", totalRemoved))));

        // Per-layer sizes
        for (Map.Entry<String, LayerSize> entry : byLayer.entrySet()) {
            String layer = entry.getKey();
            LayerSize size = entry.getValue();
            facts.add(new Fact(
                    "F0",
                    FactKind.SIZE,
                    FactSource.GIT,
                    context.scope().head(),
                    layer + ": " + size.files + " files, +" + size.added + " -" + size.removed,
                    JsonUtil.toJson(Map.of(
                            "layer", layer,
                            "files", size.files,
                            "added", size.added,
                            "removed", size.removed))));
        }

        return facts;
    }

    /**
     * Extracts the layer name from a file path. For netspring, top-level directories like polymon/,
     * firewatch/, opal/ are layers (DESIGN §1.4). Files at the root (no slash) are in the "root"
     * layer.
     */
    private String extractLayer(RepoPath path) {
        String p = path.value();
        if (p.contains("/")) {
            return p.substring(0, p.indexOf('/'));
        }
        return "root";
    }

    private record LayerSize(int files, int added, int removed) {}
}
