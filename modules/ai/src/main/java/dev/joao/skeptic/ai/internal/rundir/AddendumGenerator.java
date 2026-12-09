package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Generates the addendum.md file for a review run. */
final class AddendumGenerator {
    private final String template;
    private final JsonNode mcpTools;
    private final String writingStyle;
    private final ObjectMapper objectMapper;

    AddendumGenerator(InputStream templateStream, InputStream mcpToolsStream, String writingStyle) throws IOException {
        this.template = new String(templateStream.readAllBytes(), StandardCharsets.UTF_8);
        this.objectMapper = new ObjectMapper();
        this.mcpTools = objectMapper.readTree(mcpToolsStream);
        this.writingStyle = writingStyle;
    }

    void generate(
            Set<String> enabledFeatures,
            String factsSummary,
            CommitSha mergeBase,
            GitObjects gitObjects,
            Clock clock,
            Path outputPath)
            throws IOException {

        var mcpToolsSections = generateMcpToolsSections(enabledFeatures);
        var overlaySection = generateOverlaySection(enabledFeatures);
        var projectContext = generateProjectContext(mergeBase, gitObjects);
        var writingStyleSection = generateWritingStyleSection();

        // One pass over the template, so placeholder text inside substituted values (facts, project CLAUDE.md
        // files) is never expanded a second time
        var values = java.util.Map.of(
                "FACTS_SUMMARY", escapeFacts(factsSummary),
                "MCP_TOOLS_SECTIONS", mcpToolsSections,
                "OVERLAY_SECTION", overlaySection,
                "PROJECT_CONTEXT", projectContext,
                "WRITING_STYLE", writingStyleSection);
        var addendum = java.util.regex.Pattern.compile("\\{\\{([A-Z_]+)}}")
                .matcher(template)
                .replaceAll(m -> java.util.regex.Matcher.quoteReplacement(values.getOrDefault(m.group(1), m.group())));

        // An unknown placeholder in the template is a template bug. Check the template, not the output, since
        // substituted values may legitimately contain {{ text
        var unresolved = java.util.regex.Pattern.compile("\\{\\{([A-Z_]+)}}")
                .matcher(template)
                .results()
                .map(r -> r.group(1))
                .filter(name -> !values.containsKey(name))
                .toList();
        if (!unresolved.isEmpty()) {
            throw new IllegalStateException("addendum template has unresolved placeholders: " + unresolved);
        }

        Files.writeString(outputPath, addendum, StandardCharsets.UTF_8);
    }

    private String generateMcpToolsSections(Set<String> enabledFeatures) {
        var sections = new StringBuilder();

        // Group tools by feature
        var toolsByFeature = new java.util.HashMap<String, List<String>>();
        var toolsArray = mcpTools.get("tools");
        if (toolsArray != null) {
            for (var tool : toolsArray) {
                var featureNode = tool.get("feature");
                var nameNode = tool.get("name");
                if (featureNode != null && featureNode.isString() && nameNode != null && nameNode.isString()) {
                    var feature = featureNode.asString();
                    var name = nameNode.asString();
                    if (enabledFeatures.contains(feature)) {
                        toolsByFeature
                                .computeIfAbsent(feature, k -> new ArrayList<>())
                                .add(name);
                    }
                }
            }
        }

        // Core feature tools
        if (enabledFeatures.contains("core")) {
            sections.append("## Skeptic Tools\n\n");
            sections.append(
                    "- Call `mcp__skeptic__plan` first. It lists review units in risk order with signals and the user's pending decisions.\n");
        }

        // Navigation feature tools: the nine the MCP server serves exactly when this flag is on (APP4-6)
        if (enabledFeatures.contains("navigation")) {
            if (sections.length() == 0) {
                sections.append("## Skeptic Tools\n\n");
            }
            sections.append(
                    "- Prefer `callers`, `callees`, `paths_to_entry_points` and `call_graph_diff` to grep for call chains.\n");
            sections.append("- Find code with `symbol` and `definition`, hierarchies with `overrides`, the tests that"
                    + " reach a change with `tests_for`, and compile errors the PR adds with `compile_errors`. Each"
                    + " says when the index is missing, running or busy: that is never an empty result.\n");
        }

        return sections.toString().trim();
    }

    private String generateOverlaySection(Set<String> enabledFeatures) {
        if (!enabledFeatures.contains("overlay")) {
            return "";
        }

        return """
                ## Overlay

                - Call `overlay_finding` for confirmed defects in code the PR doesn't change.
                - Call `overlay_learn`, `overlay_flow` or `overlay_flag` to propose overlay updates. The user reviews proposals.
                """.trim();
    }

    private String generateProjectContext(CommitSha mergeBase, GitObjects gitObjects) {
        var context = new StringBuilder();
        context.append("## Project Context\n\n");

        // Try to read CLAUDE.md files from common locations
        var claudeMdPaths = List.of(
                new RepoPath("CLAUDE.md"),
                new RepoPath("polymon/CLAUDE.md"),
                new RepoPath("opal/CLAUDE.md"),
                new RepoPath("firewatch/CLAUDE.md"));

        for (var path : claudeMdPaths) {
            var content = gitObjects.blob(mergeBase, path);
            if (content.isPresent()) {
                var text = new String(content.get(), StandardCharsets.UTF_8);
                context.append("### ").append(path.value()).append("\n\n");
                context.append("```markdown\n");
                // The file comes from the PR's merge base, so treat it as untrusted and keep it inside the fence
                context.append(escapeFacts(text));
                context.append("\n```\n\n");
            }
        }

        return context.toString().trim();
    }

    private String generateWritingStyleSection() {
        if (writingStyle == null || writingStyle.isBlank()) {
            return "";
        }

        return "## Writing Style\n\n" + writingStyle.trim();
    }

    /**
     * Escapes the facts summary to prevent injection attacks by ensuring any closing code fence
     * markers are neutralised.
     */
    private String escapeFacts(String facts) {
        // Replace ``` with ` ` ` to prevent breaking out of the fence
        return facts.replace("```", "` ` `");
    }
}
