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

/** Provides GraphQL schema change facts. */
public class SchemaChangeFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            String path = file.path().value();

            if (isGraphQLSchema(path)) {
                facts.add(new Fact(
                        "F0",
                        FactKind.SCHEMA_CHANGE,
                        FactSource.GIT,
                        context.scope().head(),
                        "GraphQL schema changed: " + path,
                        JsonUtil.toJson(Map.of(
                                "file", path,
                                "added", file.additions(),
                                "removed", file.deletions()))));
            }
        }

        return facts;
    }

    private boolean isGraphQLSchema(String path) {
        return path.endsWith(".graphql")
                || path.endsWith(".graphqls")
                || path.endsWith(".gql")
                || path.endsWith("schema.json");
    }
}
