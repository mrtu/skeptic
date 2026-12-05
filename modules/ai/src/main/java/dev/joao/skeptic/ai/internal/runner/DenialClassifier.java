package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.runner.RunOutcome.Denial;
import dev.joao.skeptic.ai.runner.RunOutcome.Denial.Category;
import dev.joao.skeptic.ai.stream.ResultEvent.PermissionDenial;
import java.util.Set;
import java.util.regex.Pattern;

/** Flags write and network denials (DESIGN §7.6). */
public final class DenialClassifier {
    private static final Set<String> WRITE_TOOLS = Set.of("Edit", "Write", "MultiEdit", "NotebookEdit");
    private static final Set<String> NETWORK_TOOLS = Set.of("WebFetch", "WebSearch");
    private static final Pattern NETWORK_COMMAND =
            Pattern.compile("(^|[\\s;|&(`$])(curl|wget|nc|ncat|netcat|ssh|scp|sftp|rsync|telnet|ftp|http|https)(\\s|$)"
                    + "|/dev/(tcp|udp)/|https?://"
                    + "|(^|[\\s;|&(])git\\s+(push|fetch|pull|clone|ls-remote)\\b"
                    + "|(^|[\\s;|&(])gh\\s+api\\b.*(-X|--method)\\s*(POST|PUT|PATCH|DELETE)");
    private static final Pattern WRITE_COMMAND = Pattern.compile(
            "[^0-9&]>{1,2}|^>|(^|[\\s;|&(])(rm|mv|cp|tee|touch|mkdir|rmdir|chmod|chown|ln|truncate|dd|install)(\\s|$)"
                    + "|(^|[\\s;|&(])sed\\s+(-[a-zA-Z]*i|--in-place)"
                    + "|(^|[\\s;|&(])git\\s+(commit|push|reset|checkout|apply|am|rebase|merge|tag|branch)\\b");

    private DenialClassifier() {}

    public static Denial classify(PermissionDenial denial) {
        String tool = denial.toolName();
        String inputJson = denial.toolInput().toString();
        Category category;
        if (WRITE_TOOLS.contains(tool)) {
            category = Category.WRITE;
        } else if (NETWORK_TOOLS.contains(tool)) {
            category = Category.NETWORK;
        } else if (tool.equals("Bash")) {
            String command = denial.toolInput().path("command").asString("");
            if (NETWORK_COMMAND.matcher(command).find()) {
                category = Category.NETWORK;
            } else if (WRITE_COMMAND.matcher(command).find()) {
                category = Category.WRITE;
            } else {
                category = Category.OTHER;
            }
        } else {
            category = Category.OTHER;
        }
        return new Denial(tool, denial.toolUseId(), inputJson, category);
    }
}
