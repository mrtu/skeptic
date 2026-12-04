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

/** Provides dependency and build change facts (maven_install.json, BUILD). */
public class DependencyChangeFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            String path = file.path().value();

            if (path.endsWith("maven_install.json")) {
                facts.add(new Fact(
                        "F0",
                        FactKind.DEPENDENCY_CHANGE,
                        FactSource.GIT,
                        context.scope().head(),
                        "Maven dependencies changed in " + path,
                        JsonUtil.toJson(Map.of(
                                "file",
                                path,
                                "type",
                                "maven",
                                "added",
                                file.additions(),
                                "removed",
                                file.deletions()))));
            } else if (path.equals("BUILD") || path.endsWith("/BUILD")) {
                facts.add(new Fact(
                        "F0",
                        FactKind.DEPENDENCY_CHANGE,
                        FactSource.GIT,
                        context.scope().head(),
                        "BUILD file changed: " + path,
                        JsonUtil.toJson(Map.of(
                                "file",
                                path,
                                "type",
                                "bazel",
                                "added",
                                file.additions(),
                                "removed",
                                file.deletions()))));
            }
        }

        return facts;
    }
}
