package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.ExplainDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.ExplainDirectoryResult;
import dev.joao.skeptic.ai.rundir.ExplainSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Builds an explanation's run directory (AI-9) with the steps every context run shares ({@link ContextDirectories}):
 * the ask's read-only settings, {@code mcp.json} with the explain token, the explanation's addendum, then the four
 * context files, and {@code work/} left read-only on disk.
 */
public final class ExplainDirectoryBuilderImpl implements ExplainDirectoryBuilder {
    private final SettingsGenerator settings;
    private final McpConfigGenerator mcp;
    private final ExplainAddendumGenerator addendum;

    ExplainDirectoryBuilderImpl(SettingsGenerator settings, McpConfigGenerator mcp, ExplainAddendumGenerator addendum) {
        this.settings = settings;
        this.mcp = mcp;
        this.addendum = addendum;
    }

    /** A builder over the bundled templates. */
    public static ExplainDirectoryBuilder create(InputStream settingsSchema, InputStream mcpTools, String writingStyle)
            throws IOException {
        try (InputStream template = ContextDirectories.resource("/ai/rundir/settings-template.json");
                InputStream addendumTemplate = ContextDirectories.resource("/ai/rundir/explain-addendum-template.md")) {
            JsonNode contract = AskAddendumGenerator.contract(mcpTools);
            return new ExplainDirectoryBuilderImpl(
                    new SettingsGenerator(template, settingsSchema),
                    new McpConfigGenerator(),
                    new ExplainAddendumGenerator(addendumTemplate, contract, writingStyle));
        }
    }

    /** The explanation's tool names from a contract: its read tools in contract order, then the submit tool. */
    public static List<String> explainTools(InputStream mcpTools) throws IOException {
        return ExplainAddendumGenerator.tools(AskAddendumGenerator.contract(mcpTools));
    }

    @Override
    public ExplainDirectoryResult build(ExplainSpec spec) {
        ExplainDirectory dir = ExplainDirectory.under(spec.runRoot());
        try {
            Optional<String> built = ContextDirectories.existing(dir, "an explanation");
            if (built.isPresent()) {
                return new ExplainDirectoryResult.Invalid(List.of(built.get()));
            }
            Optional<List<String>> refused =
                    ContextDirectories.prepare(dir, settings, mcp, spec.mcpUrl(), spec.mcpToken(), addendum.generate());
            if (refused.isPresent()) {
                return new ExplainDirectoryResult.Invalid(refused.get());
            }
            write(dir, "stories.md", ExplainContext.stories(spec));
            write(dir, "changes.md", ExplainContext.changes(spec));
            write(dir, "overlay.md", ExplainContext.overlay(spec));
            write(dir, "review.md", ExplainContext.review(spec));
            ContextDirectories.readOnly(dir);
            return new ExplainDirectoryResult.Valid(dir);
        } catch (IOException | RuntimeException e) {
            return new ExplainDirectoryResult.Invalid(
                    List.of("Failed to build the explanation's run directory: " + e.getMessage()));
        }
    }

    private static void write(ExplainDirectory dir, String name, String text) throws IOException {
        Files.writeString(dir.context().resolve(name), text, StandardCharsets.UTF_8);
    }
}
