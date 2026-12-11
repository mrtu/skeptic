package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.ai.rundir.ContextWorkspace;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;

/**
 * The steps every read-only context run's directory shares (an ask's and an explanation's): the directories, the
 * narrowed settings validated against the schema, {@code mcp.json} with the job's token, the addendum, and
 * {@code work/} left read-only on disk ({@code r-x}, files {@code r--}) once the context files are written, so even a
 * tool that escaped the permission rules could not change them.
 */
final class ContextDirectories {
    private ContextDirectories() {}

    /** Why {@code dir} can't be built, empty when it can: its {@code work/} exists, so it was built before. */
    static Optional<String> existing(ContextWorkspace dir, String kind) {
        if (Files.exists(dir.work(), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.of("the run directory has a work/ already: " + kind + " is built once, in a new directory");
        }
        return Optional.empty();
    }

    /**
     * Creates {@code control/}, {@code config/} and {@code context/}, then writes the settings, {@code mcp.json} and
     * the addendum. The settings come first and stop the build when the schema refuses them.
     *
     * @return the schema's reasons when it refused the settings, empty when every file was written
     */
    static Optional<List<String>> prepare(
            ContextWorkspace dir,
            SettingsGenerator settings,
            McpConfigGenerator mcp,
            String mcpUrl,
            String mcpToken,
            String addendum)
            throws IOException {
        Files.createDirectories(dir.control());
        Files.createDirectories(dir.config());
        Files.createDirectories(dir.context());

        if (settings.generateAsk(dir.root(), dir.settingsFile()) instanceof SettingsResult.Invalid invalid) {
            return Optional.of(invalid.reasons());
        }
        mcp.generate(mcpUrl, mcpToken, dir.mcpConfigFile());
        Files.writeString(dir.addendumFile(), addendum, StandardCharsets.UTF_8);
        return Optional.empty();
    }

    /** {@code work/} and everything in it read-only on disk: files {@code r--------}, directories {@code r-x------}. */
    static void readOnly(ContextWorkspace dir) throws IOException {
        try (var files = Files.list(dir.context())) {
            for (var file : files.toList()) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--------"));
            }
        }
        Files.setPosixFilePermissions(dir.context(), PosixFilePermissions.fromString("r-x------"));
        Files.setPosixFilePermissions(dir.work(), PosixFilePermissions.fromString("r-x------"));
    }

    /** A bundled resource, or an {@link IOException} naming it. */
    static InputStream resource(String name) throws IOException {
        InputStream in = ContextDirectories.class.getResourceAsStream(name);
        if (in == null) {
            throw new IOException(name + " is not on the classpath");
        }
        return in;
    }
}
