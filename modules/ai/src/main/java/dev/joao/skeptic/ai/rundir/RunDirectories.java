package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.ai.internal.rundir.RunDirectoryBuilders;
import java.io.IOException;
import java.io.InputStream;

/** Public entry point for creating a {@link RunDirectoryBuilder}, for wiring in other modules. */
public final class RunDirectories {
    /**
     * Classpath resource of the bundled Claude settings schema: a byte-for-byte copy of
     * {@code contracts/claude-settings.schema.json}, so an installed app needs no file from the repository.
     */
    public static final String SETTINGS_SCHEMA_RESOURCE = "/ai/rundir/claude-settings.schema.json";

    private RunDirectories() {}

    /**
     * Creates a builder that validates settings against the given schema and advertises tools from the given contract.
     *
     * @param settingsSchema the Claude settings JSON schema ({@code contracts/claude-settings.schema.json}), for
     *     example {@link #settingsSchema()}
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @param writingStyle the Writing Style section for the addendum, or an empty string
     * @throws IOException if the schema, contract or bundled templates cannot be read
     */
    public static RunDirectoryBuilder builder(InputStream settingsSchema, InputStream mcpTools, String writingStyle)
            throws IOException {
        return RunDirectoryBuilders.create(settingsSchema, mcpTools, writingStyle);
    }

    /**
     * The bundled Claude settings schema ({@link #SETTINGS_SCHEMA_RESOURCE}). The caller closes it.
     *
     * @throws IOException if the resource is missing from the classpath
     */
    public static InputStream settingsSchema() throws IOException {
        InputStream in = RunDirectories.class.getResourceAsStream(SETTINGS_SCHEMA_RESOURCE);
        if (in == null) {
            throw new IOException(SETTINGS_SCHEMA_RESOURCE + " is not on the classpath");
        }
        return in;
    }
}
