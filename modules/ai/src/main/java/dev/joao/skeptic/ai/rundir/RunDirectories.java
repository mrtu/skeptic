package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.ai.internal.rundir.RunDirectoryBuilders;
import java.io.IOException;
import java.io.InputStream;

/** Public entry point for creating a {@link RunDirectoryBuilder}, for wiring in other modules. */
public final class RunDirectories {
    private RunDirectories() {}

    /**
     * Creates a builder that validates settings against the given schema and advertises tools from the given contract.
     *
     * @param settingsSchema the Claude settings JSON schema ({@code contracts/claude-settings.schema.json})
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @param writingStyle the Writing Style section for the addendum, or an empty string
     * @throws IOException if the schema, contract or bundled templates cannot be read
     */
    public static RunDirectoryBuilder builder(InputStream settingsSchema, InputStream mcpTools, String writingStyle)
            throws IOException {
        return RunDirectoryBuilders.create(settingsSchema, mcpTools, writingStyle);
    }
}
