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

/** Provides config key facts (changed config files). */
public class ConfigKeyFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            String path = file.path().value();

            if (isConfigFile(path)) {
                facts.add(new Fact(
                        "F0",
                        FactKind.CONFIG_KEY,
                        FactSource.GIT,
                        context.scope().head(),
                        "Config file changed: " + path,
                        JsonUtil.toJson(Map.of(
                                "file", path,
                                "added", file.additions(),
                                "removed", file.deletions()))));
            }
        }

        return facts;
    }

    private boolean isConfigFile(String path) {
        return path.endsWith(".properties")
                || path.endsWith(".yml")
                || path.endsWith(".yaml")
                || path.endsWith("application.conf")
                || (path.contains("/config/") && !path.endsWith(".java"));
    }
}
