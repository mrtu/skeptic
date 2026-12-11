package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.rundir.AskDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.AskDirectoryResult;
import dev.joao.skeptic.ai.rundir.AskSpec;
import dev.joao.skeptic.core.git.GitObjects;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Builds an ask's run directory (THR §2.2). The settings come first and stop the build when the schema refuses them.
 * {@code work/} and {@code work/context/} are left read-only on disk too ({@code r-x}, files {@code r--}), so even a
 * tool that escaped the permission rules could not change them.
 */
public final class AskDirectoryBuilderImpl implements AskDirectoryBuilder {
    /** The largest review file copied to {@code context/review.md}. */
    static final long MAX_REVIEW_BYTES = 4L * 1024 * 1024;

    private final SettingsGenerator settings;
    private final McpConfigGenerator mcp;
    private final AskAddendumGenerator addendum;

    AskDirectoryBuilderImpl(SettingsGenerator settings, McpConfigGenerator mcp, AskAddendumGenerator addendum) {
        this.settings = settings;
        this.mcp = mcp;
        this.addendum = addendum;
    }

    /** A builder over the bundled templates. */
    public static AskDirectoryBuilder create(InputStream settingsSchema, InputStream mcpTools, String writingStyle)
            throws IOException {
        try (InputStream template = resource("/ai/rundir/settings-template.json");
                InputStream addendumTemplate = resource("/ai/rundir/ask-addendum-template.md")) {
            JsonNode contract = AskAddendumGenerator.contract(mcpTools);
            return new AskDirectoryBuilderImpl(
                    new SettingsGenerator(template, settingsSchema),
                    new McpConfigGenerator(),
                    new AskAddendumGenerator(addendumTemplate, contract, writingStyle));
        }
    }

    /** The ask's tool names from a contract, in its order. */
    public static List<String> askTools(InputStream mcpTools) throws IOException {
        return AskAddendumGenerator.tools(AskAddendumGenerator.contract(mcpTools));
    }

    private static InputStream resource(String name) throws IOException {
        InputStream in = AskDirectoryBuilderImpl.class.getResourceAsStream(name);
        if (in == null) {
            throw new IOException(name + " is not on the classpath");
        }
        return in;
    }

    @Override
    public AskDirectoryResult build(AskSpec spec, GitObjects git) {
        AskDirectory dir = AskDirectory.under(spec.runRoot());
        try {
            if (Files.exists(dir.work(), LinkOption.NOFOLLOW_LINKS)) {
                return new AskDirectoryResult.Invalid(
                        List.of("the run directory has a work/ already: an ask is built once, in a new directory"));
            }
            Optional<byte[]> review = Optional.empty();
            if (spec.reviewFile().isPresent()) {
                Optional<String> problem = reviewProblem(spec.reviewFile().get());
                if (problem.isPresent()) {
                    return new AskDirectoryResult.Invalid(List.of(problem.get()));
                }
                review = Optional.of(read(spec.reviewFile().get()));
            }

            Files.createDirectories(dir.control());
            Files.createDirectories(dir.config());
            Files.createDirectories(dir.context());

            if (settings.generateAsk(dir.root(), dir.settingsFile()) instanceof SettingsResult.Invalid invalid) {
                return new AskDirectoryResult.Invalid(invalid.reasons());
            }
            mcp.generate(spec.mcpUrl(), spec.mcpToken(), dir.mcpConfigFile());
            Files.writeString(dir.addendumFile(), addendum.generate(), StandardCharsets.UTF_8);

            Files.writeString(dir.context().resolve("finding.md"), AskContext.finding(spec), StandardCharsets.UTF_8);
            Files.writeString(dir.context().resolve("code.md"), AskContext.code(spec, git), StandardCharsets.UTF_8);
            Files.writeString(
                    dir.context().resolve("thread.md"), AskContext.thread(spec.thread()), StandardCharsets.UTF_8);
            if (review.isPresent()) {
                Files.write(dir.context().resolve("review.md"), review.get());
            }
            readOnly(dir);
            return new AskDirectoryResult.Valid(dir);
        } catch (IOException | RuntimeException e) {
            return new AskDirectoryResult.Invalid(
                    List.of("Failed to build the ask's run directory: " + e.getMessage()));
        }
    }

    /** Why the review file can't be copied: a link, not a regular file, or too large. */
    private static Optional<String> reviewProblem(Path file) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.of("the review file does not exist: " + file);
        }
        BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            return Optional.of("the review file is not a regular file (a link or a directory): " + file);
        }
        if (attributes.size() > MAX_REVIEW_BYTES) {
            return Optional.of("the review file is over " + MAX_REVIEW_BYTES + " bytes: " + file);
        }
        return Optional.empty();
    }

    private static byte[] read(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size > MAX_REVIEW_BYTES) {
                throw new IOException("the review file grew over " + MAX_REVIEW_BYTES + " bytes");
            }
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                // read it all
            }
            return java.util.Arrays.copyOf(buffer.array(), buffer.position());
        }
    }

    /** {@code work/} and everything in it read-only on disk: files {@code r--------}, directories {@code r-x------}. */
    private static void readOnly(AskDirectory dir) throws IOException {
        try (var files = Files.list(dir.context())) {
            for (Path file : files.toList()) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--------"));
            }
        }
        Files.setPosixFilePermissions(dir.context(), PosixFilePermissions.fromString("r-x------"));
        Files.setPosixFilePermissions(dir.work(), PosixFilePermissions.fromString("r-x------"));
    }
}
