package dev.joao.skeptic.analyse.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactsPack;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders a facts pack summary with a token cap. Drops lower-priority facts first and reports how
 * many were dropped. Untrusted text is quoted and escaped, never interpolated as prose.
 */
public class FactsSummaryRenderer {
    private static final int DEFAULT_TOKEN_CAP = 2000;
    private static final int CHARS_PER_TOKEN = 4; // Conservative estimate

    private final int tokenCap;

    public FactsSummaryRenderer() {
        this(DEFAULT_TOKEN_CAP);
    }

    public FactsSummaryRenderer(int tokenCap) {
        this.tokenCap = tokenCap;
    }

    /**
     * Renders a summary of the facts pack. If the full summary exceeds the token cap, lower-priority
     * facts are dropped and a note about the dropped count is included.
     */
    public String render(FactsPack pack) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Facts for PR #").append(pack.pr().value());
        sb.append(" at ").append(pack.head().hex().substring(0, 7)).append("\n\n");

        List<Fact> prioritized = prioritize(pack.facts());
        List<String> renderedFacts = new ArrayList<>();
        int droppedCount = 0;

        for (Fact fact : prioritized) {
            String rendered = renderFact(fact);
            renderedFacts.add(rendered);

            // Check if we're approaching the cap
            String current = sb.toString() + String.join("\n", renderedFacts);
            if (estimateTokens(current) > tokenCap) {
                // Drop this fact and all remaining lower-priority facts
                renderedFacts.remove(renderedFacts.size() - 1);
                droppedCount = prioritized.size() - renderedFacts.size();
                break;
            }
        }

        for (String rendered : renderedFacts) {
            sb.append(rendered).append("\n");
        }

        if (droppedCount > 0) {
            sb.append("\n_(Dropped ").append(droppedCount).append(" lower-priority facts due to token cap)_\n");
        }

        return sb.toString();
    }

    private List<Fact> prioritize(List<Fact> facts) {
        // Priority order: CI_CHECK, THREADS, TEXT_SIGNAL, prior findings/decisions,
        // then SIZE, FILE_CLASS, STACK, SCHEMA_CHANGE, MIGRATION, DEPENDENCY_CHANGE, CONFIG_KEY
        List<Fact> result = new ArrayList<>();

        // High priority
        facts.stream()
                .filter(f -> f.kind().toString().equals("CI_CHECK")
                        || f.kind().toString().equals("THREADS"))
                .forEach(result::add);

        // Medium-high priority
        facts.stream()
                .filter(f -> f.kind().toString().equals("TEXT_SIGNAL")
                        || f.kind().toString().equals("PRIOR_FINDINGS")
                        || f.kind().toString().equals("PENDING_DECISION"))
                .forEach(result::add);

        // Medium priority
        facts.stream()
                .filter(f -> f.kind().toString().equals("SCHEMA_CHANGE")
                        || f.kind().toString().equals("MIGRATION"))
                .forEach(result::add);

        // Lower priority
        facts.stream().filter(f -> !result.contains(f)).forEach(result::add);

        return result;
    }

    private String renderFact(Fact fact) {
        // Escape and quote the title to prevent untrusted text from being interpreted as markup
        String safeTitle = escapeUntrustedText(fact.title());
        return "- **" + fact.kind() + "**: " + safeTitle;
    }

    private String escapeUntrustedText(String text) {
        // Escape markdown special characters and quote the text
        return "`" + text.replace("`", "\\`") + "`";
    }

    private int estimateTokens(String text) {
        return text.length() / CHARS_PER_TOKEN;
    }
}
