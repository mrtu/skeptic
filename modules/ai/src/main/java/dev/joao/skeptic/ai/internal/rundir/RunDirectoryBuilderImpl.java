package dev.joao.skeptic.ai.internal.rundir;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.core.git.GitObjects;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

/** Implementation of {@link RunDirectoryBuilder}. */
public final class RunDirectoryBuilderImpl implements RunDirectoryBuilder {
    private final SettingsGenerator settingsGenerator;
    private final McpConfigGenerator mcpConfigGenerator;
    private final SkillCopier skillCopier;
    private final AddendumGenerator addendumGenerator;

    public RunDirectoryBuilderImpl(
            SettingsGenerator settingsGenerator,
            McpConfigGenerator mcpConfigGenerator,
            SkillCopier skillCopier,
            AddendumGenerator addendumGenerator) {
        this.settingsGenerator = settingsGenerator;
        this.mcpConfigGenerator = mcpConfigGenerator;
        this.skillCopier = skillCopier;
        this.addendumGenerator = addendumGenerator;
    }

    @Override
    public RunDirectoryResult build(RunSpec spec, GitObjects gitObjects, Clock clock) {
        try {
            // Create directory structure
            var dirs = createDirectoryStructure(spec.runRoot());

            // Generate and validate settings
            var settingsResult = settingsGenerator.generate(spec.runRoot(), dirs.settingsFile());
            if (settingsResult instanceof SettingsResult.Invalid invalid) {
                return new RunDirectoryResult.Invalid(invalid.reasons());
            }

            // Generate MCP config
            mcpConfigGenerator.generate(spec.mcpUrl(), spec.mcpToken(), dirs.mcpConfigFile());

            // Copy skill and compute hash
            var skillHash = skillCopier.copy(spec.skillSourceDir(), dirs.skillDir());

            // Generate addendum
            addendumGenerator.generate(
                    spec.enabledFeatureKeys(),
                    spec.factsSummary(),
                    spec.sinceLastReview(),
                    spec.userContext(),
                    spec.mergeBase(),
                    gitObjects,
                    clock,
                    dirs.addendumFile());

            return new RunDirectoryResult.Valid(new RunDirectory(
                    dirs.repo(),
                    dirs.work(),
                    dirs.config(),
                    dirs.control(),
                    dirs.settingsFile(),
                    dirs.mcpConfigFile(),
                    dirs.addendumFile(),
                    dirs.reviewsDir(),
                    skillHash));
        } catch (IOException e) {
            return new RunDirectoryResult.Invalid(List.of("Failed to build run directory: " + e.getMessage()));
        }
    }

    private DirectoryPaths createDirectoryStructure(Path runRoot) throws IOException {
        var control = runRoot.resolve("control");
        var config = runRoot.resolve("config");
        var work = runRoot.resolve("work");
        var repo = runRoot.resolve("repo");

        Files.createDirectories(control.resolve("bin"));
        Files.createDirectories(control.resolve("replay"));
        Files.createDirectories(config.resolve("skills"));
        Files.createDirectories(work.resolve("review"));
        Files.createDirectories(work.resolve("tmp"));
        Files.createDirectories(repo);

        var settingsFile = control.resolve("settings.json");
        var mcpConfigFile = control.resolve("mcp.json");
        var addendumFile = control.resolve("addendum.md");
        var skillDir = config.resolve("skills").resolve("code-review");
        var reviewsDir = work.resolve("review");

        return new DirectoryPaths(
                repo, work, config, control, settingsFile, mcpConfigFile, addendumFile, skillDir, reviewsDir);
    }

    private record DirectoryPaths(
            Path repo,
            Path work,
            Path config,
            Path control,
            Path settingsFile,
            Path mcpConfigFile,
            Path addendumFile,
            Path skillDir,
            Path reviewsDir) {}
}
