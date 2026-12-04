package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import java.io.IOException;
import java.io.InputStream;

/** Factory for creating {@link RunDirectoryBuilder} instances. */
public final class RunDirectoryBuilders {
    private RunDirectoryBuilders() {}

    /**
     * Creates a production {@link RunDirectoryBuilder} with the default settings schema and MCP
     * tools contract.
     *
     * @param settingsSchemaStream input stream for the Claude settings JSON schema
     * @param mcpToolsStream input stream for the MCP tools contract
     * @param writingStyle the Writing Style section from the user's CLAUDE.md, or empty string
     * @throws IOException if resources cannot be loaded
     */
    public static RunDirectoryBuilder create(
            InputStream settingsSchemaStream, InputStream mcpToolsStream, String writingStyle) throws IOException {
        var templateStream = RunDirectoryBuilders.class.getResourceAsStream("/ai/rundir/settings-template.json");
        var addendumTemplateStream = RunDirectoryBuilders.class.getResourceAsStream("/ai/rundir/addendum-template.md");

        if (templateStream == null || addendumTemplateStream == null) {
            throw new IllegalStateException("Missing required templates");
        }

        var settingsGenerator = new SettingsGenerator(templateStream, settingsSchemaStream);
        var mcpConfigGenerator = new McpConfigGenerator();
        var skillCopier = new SkillCopier();
        var addendumGenerator = new AddendumGenerator(addendumTemplateStream, mcpToolsStream, writingStyle);

        return new RunDirectoryBuilderImpl(settingsGenerator, mcpConfigGenerator, skillCopier, addendumGenerator);
    }
}
