package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.ai.internal.rundir.AskDirectoryBuilderImpl;
import dev.joao.skeptic.ai.internal.rundir.ExplainDirectoryBuilderImpl;
import dev.joao.skeptic.ai.internal.rundir.RunDirectoryBuilders;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Public entry point for creating a {@link RunDirectoryBuilder}, for wiring in other modules. */
public final class RunDirectories {
    /**
     * Classpath resource of the bundled Claude settings schema: a byte-for-byte copy of
     * {@code contracts/claude-settings.schema.json}, so an installed app needs no file from the repository.
     */
    public static final String SETTINGS_SCHEMA_RESOURCE = "/ai/rundir/claude-settings.schema.json";

    private RunDirectories() {}

    /**
     * Deletes a run directory and everything in it. Symbolic links are deleted, never followed, so a link the agent
     * left in the run can't make this delete anything outside it. Directories the run made read-only are made
     * writable by their owner first. A missing directory is not an error.
     *
     * @throws IOException if {@code root} is a symbolic link, or something in it can't be deleted
     */
    public static void delete(Path root) throws IOException {
        if (Files.isSymbolicLink(root)) {
            throw new IOException("not deleting a run directory that is a symbolic link: " + root);
        }
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS);
                Set<PosixFilePermission> owner = EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE);
                if (!permissions.containsAll(owner)) {
                    Set<PosixFilePermission> writable = EnumSet.copyOf(owner);
                    writable.addAll(permissions);
                    Files.setPosixFilePermissions(dir, writable);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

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
     * Creates the builder of an ask's run directory (THR §2.2), with the review's settings template narrowed and
     * validated against the given schema, and the ask's tools from the given contract.
     *
     * @param settingsSchema the Claude settings JSON schema, for example {@link #settingsSchema()}
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @param writingStyle the Writing Style section for the addendum, or an empty string
     * @throws IOException if the schema, contract or bundled templates cannot be read
     */
    public static AskDirectoryBuilder askBuilder(InputStream settingsSchema, InputStream mcpTools, String writingStyle)
            throws IOException {
        return AskDirectoryBuilderImpl.create(settingsSchema, mcpTools, writingStyle);
    }

    /**
     * The MCP tools an ask is served (THR §2.3), as {@code system/init} lists them ({@code mcp__skeptic__<name>}), in
     * contract order: every {@code read} tool but {@code plan}, {@code unit} and {@code overlay}, and every {@code ask}
     * tool, then every {@code note} tool whose {@code runs} names {@code ask}, so {@code submit_graph_note} (REF-4,
     * FIX-38). For {@code StartupExpectations.ask}.
     *
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @throws IOException if the contract cannot be read
     */
    public static List<String> askMcpTools(InputStream mcpTools) throws IOException {
        byte[] contract = mcpTools.readAllBytes();
        List<String> names = new ArrayList<>(AskDirectoryBuilderImpl.askTools(new ByteArrayInputStream(contract)));
        names.addAll(noteTools(contract, "ask"));
        return names.stream().map(name -> "mcp__skeptic__" + name).toList();
    }

    /**
     * The contract's tools of kind {@code note} whose runs name the given run, in contract order: the tools a
     * review, an ask or an explanation shares, such as {@code submit_graph_note}.
     */
    private static List<String> noteTools(byte[] contract, String run) throws IOException {
        JsonNode tools;
        try {
            tools = new ObjectMapper().readTree(contract).path("tools");
        } catch (RuntimeException e) {
            throw new IOException("cannot read the MCP tools contract", e);
        }
        List<String> names = new ArrayList<>();
        for (JsonNode tool : tools) {
            if (!tool.path("kind").asString().equals("note")) {
                continue;
            }
            for (JsonNode named : tool.path("runs")) {
                if (named.asString().equals(run)) {
                    names.add(tool.path("name").asString());
                }
            }
        }
        return names;
    }

    /**
     * Creates the builder of an explanation's run directory (AI-9): the ask's read-only settings validated against the
     * given schema, and the explanation's tools from the given contract.
     *
     * @param settingsSchema the Claude settings JSON schema, for example {@link #settingsSchema()}
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @param writingStyle the Writing Style section for the addendum, or an empty string
     * @throws IOException if the schema, contract or bundled templates cannot be read
     * @throws IllegalStateException if the contract has no {@code submit_explanation} or its {@code reads} names a
     *     tool that is not a read tool
     */
    public static ExplainDirectoryBuilder explainBuilder(
            InputStream settingsSchema, InputStream mcpTools, String writingStyle) throws IOException {
        return ExplainDirectoryBuilderImpl.create(settingsSchema, mcpTools, writingStyle);
    }

    /**
     * The MCP tools an explanation is served (AI-9), as {@code system/init} lists them ({@code mcp__skeptic__<name>}):
     * the read tools {@code submit_explanation}'s {@code reads} names, in contract order, then
     * {@code submit_explanation}, then every {@code note} tool whose {@code runs} names {@code explain}, so
     * {@code submit_graph_note} (REF-4, FIX-38). For {@code StartupExpectations.explain}.
     *
     * @param mcpTools the MCP tools contract ({@code contracts/mcp-tools.json})
     * @throws IOException if the contract cannot be read
     */
    public static List<String> explainMcpTools(InputStream mcpTools) throws IOException {
        byte[] contract = mcpTools.readAllBytes();
        List<String> names =
                new ArrayList<>(ExplainDirectoryBuilderImpl.explainTools(new ByteArrayInputStream(contract)));
        names.addAll(noteTools(contract, "explain"));
        return names.stream().map(name -> "mcp__skeptic__" + name).toList();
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
