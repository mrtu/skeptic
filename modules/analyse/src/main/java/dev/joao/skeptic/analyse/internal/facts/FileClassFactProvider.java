package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Provides file class facts: generated, test, docs, config files. */
public class FileClassFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<String> generated = new ArrayList<>();
        List<String> test = new ArrayList<>();
        List<String> docs = new ArrayList<>();
        List<String> config = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            RepoPath path = file.path();
            String p = path.value();

            if (isGenerated(p)) {
                generated.add(p);
            }
            if (isTest(p)) {
                test.add(p);
            }
            if (isDocs(p)) {
                docs.add(p);
            }
            if (isConfig(p)) {
                config.add(p);
            }
        }

        List<Fact> facts = new ArrayList<>();

        if (!generated.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.FILE_CLASS,
                    FactSource.GIT,
                    context.scope().head(),
                    "Generated files: " + generated.size(),
                    JsonUtil.toJson(Map.of("class", "generated", "files", generated))));
        }

        if (!test.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.FILE_CLASS,
                    FactSource.GIT,
                    context.scope().head(),
                    "Test files: " + test.size(),
                    JsonUtil.toJson(Map.of("class", "test", "files", test))));
        }

        if (!docs.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.FILE_CLASS,
                    FactSource.GIT,
                    context.scope().head(),
                    "Documentation files: " + docs.size(),
                    JsonUtil.toJson(Map.of("class", "docs", "files", docs))));
        }

        if (!config.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.FILE_CLASS,
                    FactSource.GIT,
                    context.scope().head(),
                    "Config files: " + config.size(),
                    JsonUtil.toJson(Map.of("class", "config", "files", config))));
        }

        return facts;
    }

    private boolean isGenerated(String path) {
        return path.contains("/generated/")
                || path.contains("/target/")
                || path.endsWith(".generated.java")
                || path.contains("/build/generated/");
    }

    private boolean isTest(String path) {
        return path.contains("/test/")
                || path.contains("/tests/")
                || path.endsWith("Test.java")
                || path.endsWith("Tests.java")
                || path.endsWith("Spec.java");
    }

    private boolean isDocs(String path) {
        return path.endsWith(".md")
                || path.endsWith(".txt")
                || path.endsWith(".adoc")
                || path.contains("/docs/")
                || path.equals("README")
                || path.equals("CHANGELOG");
    }

    private boolean isConfig(String path) {
        return path.endsWith(".properties")
                || path.endsWith(".yml")
                || path.endsWith(".yaml")
                || path.endsWith(".json")
                || path.endsWith(".xml")
                || path.endsWith(".toml")
                || path.endsWith(".conf")
                || path.equals("BUILD")
                || path.equals("WORKSPACE")
                || path.endsWith(".gradle")
                || path.endsWith(".gradle.kts");
    }
}
