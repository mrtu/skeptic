package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.pr.ReviewThread;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Provides unresolved review thread facts. */
public class ThreadsFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (ReviewThread thread : context.snapshot().context().threads()) {
            if (!thread.resolved()) {
                String location = thread.path()
                        .map(p -> p.value() + thread.line().map(l -> ":" + l).orElse(""))
                        .orElse("(no file)");

                facts.add(new Fact(
                        "F0",
                        FactKind.THREADS,
                        FactSource.SNAPSHOT,
                        context.scope().head(),
                        "Unresolved thread at " + location,
                        JsonUtil.toJson(Map.of(
                                "threadId", thread.id(),
                                "path", thread.path().map(p -> p.value()).orElse(""),
                                "line", thread.line().orElse(0),
                                "commentCount", thread.comments().size()))));
            }
        }

        return facts;
    }
}
