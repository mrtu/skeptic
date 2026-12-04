package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Provides text-level signal facts from added lines: broad catch, empty catch, @Disabled, TODO
 * without a ticket.
 */
public class TextSignalFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (FileDiff file : context.diff().files()) {
            String path = file.path().value();
            if (!path.endsWith(".java")) {
                continue;
            }

            for (Hunk hunk : file.hunks()) {
                for (DiffLine line : hunk.lines()) {
                    if (line.kind() == DiffLine.Kind.ADDED) {
                        String text = line.text();
                        int lineNum = line.headLine().orElseThrow();

                        if (isBroadCatch(text)) {
                            facts.add(new Fact(
                                    "F0",
                                    FactKind.TEXT_SIGNAL,
                                    FactSource.GIT,
                                    context.scope().head(),
                                    "Broad catch at " + path + ":" + lineNum,
                                    JsonUtil.toJson(Map.of(
                                            "signal",
                                            "broad_catch",
                                            "file",
                                            path,
                                            "line",
                                            lineNum,
                                            "text",
                                            text.trim()))));
                        }

                        if (isEmptyCatch(text)) {
                            facts.add(new Fact(
                                    "F0",
                                    FactKind.TEXT_SIGNAL,
                                    FactSource.GIT,
                                    context.scope().head(),
                                    "Empty catch at " + path + ":" + lineNum,
                                    JsonUtil.toJson(Map.of(
                                            "signal",
                                            "empty_catch",
                                            "file",
                                            path,
                                            "line",
                                            lineNum,
                                            "text",
                                            text.trim()))));
                        }

                        if (isDisabled(text)) {
                            facts.add(new Fact(
                                    "F0",
                                    FactKind.TEXT_SIGNAL,
                                    FactSource.GIT,
                                    context.scope().head(),
                                    "@Disabled at " + path + ":" + lineNum,
                                    JsonUtil.toJson(Map.of(
                                            "signal",
                                            "disabled_test",
                                            "file",
                                            path,
                                            "line",
                                            lineNum,
                                            "text",
                                            text.trim()))));
                        }

                        if (isTodoWithoutTicket(text)) {
                            facts.add(new Fact(
                                    "F0",
                                    FactKind.TEXT_SIGNAL,
                                    FactSource.GIT,
                                    context.scope().head(),
                                    "TODO without ticket at " + path + ":" + lineNum,
                                    JsonUtil.toJson(Map.of(
                                            "signal",
                                            "todo_without_ticket",
                                            "file",
                                            path,
                                            "line",
                                            lineNum,
                                            "text",
                                            text.trim()))));
                        }
                    }
                }
            }
        }

        return facts;
    }

    private boolean isBroadCatch(String text) {
        return text.contains("catch")
                && (text.contains("Exception") || text.contains("Throwable"))
                && !text.contains("//");
    }

    private boolean isEmptyCatch(String text) {
        // Simple heuristic: catch followed by empty block
        return text.trim().equals("} catch (")
                || (text.contains("catch (") && text.trim().endsWith("{}"));
    }

    private boolean isDisabled(String text) {
        return text.contains("@Disabled") || text.contains("@Ignore");
    }

    private boolean isTodoWithoutTicket(String text) {
        if (!text.contains("TODO")) {
            return false;
        }
        // Has ticket if contains a pattern like PROJ-123, #123, etc.
        return !text.matches(".*[A-Z]+-\\d+.*") && !text.matches(".*#\\d+.*");
    }
}
