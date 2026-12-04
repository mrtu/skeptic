package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.git.FileDiff;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Provides Flyway migration facts (added or edited). */
public class MigrationFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            String path = file.path().value();

            if (isMigration(path)) {
                String status = file.basePath().isEmpty() ? "added" : "edited";
                facts.add(new Fact(
                        "F0",
                        FactKind.MIGRATION,
                        FactSource.GIT,
                        context.scope().head(),
                        "Flyway migration " + status + ": " + path,
                        JsonUtil.toJson(Map.of(
                                "file",
                                path,
                                "status",
                                status,
                                "added",
                                file.additions(),
                                "removed",
                                file.deletions()))));
            }
        }

        return facts;
    }

    private boolean isMigration(String path) {
        return path.contains("/db/migration/") && path.endsWith(".sql");
    }
}
