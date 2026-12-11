package dev.joao.skeptic.overlay.internal.read;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the overlay's modules: every directory holding {@code .ai/meta.json} (overlay format §1.2), as the CLI's
 * {@code overlay_check.find_ai_dirs} does. Links are never followed, the CLI's skipped directories are pruned, and the
 * walk stops after a bound of directories.
 */
public final class ModuleWalk {
    /** {@code tools/scope.py} {@code SKIP_DIR}: build output, dependencies and tool state, never modules. */
    static final Set<String> SKIPPED = Set.of(
            "node_modules",
            ".git",
            ".gitnexus",
            ".overlay",
            "dist",
            "build",
            "vendor",
            "__pycache__",
            ".venv",
            "venv",
            "target",
            "obj",
            ".next",
            "coverage",
            "bazel-out");

    private ModuleWalk() {}

    /**
     * What a walk found.
     *
     * @param dirs module directories relative to the root, sorted, {@code ""} for the root itself
     * @param complete false when the walk stopped at the bound, so modules may be missing
     */
    public record Found(List<String> dirs, boolean complete) {
        public Found {
            dirs = List.copyOf(dirs);
        }
    }

    /** The module directories under {@code root}, visiting at most {@code maxDirectories}. */
    public static Found walk(Path root, int maxDirectories) throws IOException {
        List<String> dirs = new ArrayList<>();
        boolean[] complete = {true};
        int[] visited = {0};
        Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                if (!dir.equals(root) && (SKIPPED.contains(name) || name.equals(".ai"))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (++visited[0] > maxDirectories) {
                    complete[0] = false;
                    return FileVisitResult.TERMINATE;
                }
                // An .ai that is a link would make two modules of one: it is not followed
                Path ai = dir.resolve(".ai");
                if (Files.isDirectory(ai, LinkOption.NOFOLLOW_LINKS)
                        && Files.exists(ai.resolve("meta.json"), LinkOption.NOFOLLOW_LINKS)) {
                    dirs.add(root.relativize(dir).toString().replace('\\', '/'));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                // An unreadable directory holds no module Skeptic could read
                return FileVisitResult.CONTINUE;
            }
        });
        dirs.sort(null);
        return new Found(dirs, complete[0]);
    }
}
