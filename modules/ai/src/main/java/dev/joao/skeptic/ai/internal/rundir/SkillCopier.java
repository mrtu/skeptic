package dev.joao.skeptic.ai.internal.rundir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.stream.Stream;

/** Copies the skill directory and computes a stable SHA-256 hash. */
final class SkillCopier {
    /**
     * Copies the skill from source to destination and returns the SHA-256 hash.
     *
     * <p>The hash is computed in stable order (sorted by path) over all files.
     */
    String copy(Path source, Path destination) throws IOException {
        try {
            Files.createDirectories(destination);

            // Collect all files sorted by path for stable hash
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            // Files.walk does not follow links by default. A symlink in the skill could point anywhere on disk,
            // so it fails the copy rather than being followed or skipped silently
            try (Stream<Path> paths = Files.walk(source)) {
                var all = paths.sorted().toList();
                for (var path : all) {
                    if (Files.isSymbolicLink(path)) {
                        throw new IOException("skill contains a symbolic link: " + source.relativize(path));
                    }
                }
                var sortedFiles = all.stream()
                        .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .toList();

                for (var file : sortedFiles) {
                    var relativePath = source.relativize(file);
                    var targetPath = destination.resolve(relativePath);

                    // Ensure parent directory exists
                    Files.createDirectories(targetPath.getParent());

                    // Copy file
                    Files.copy(file, targetPath);

                    // Update hash with relative path and content
                    digest.update(relativePath.toString().getBytes(StandardCharsets.UTF_8));
                    digest.update(Files.readAllBytes(file));
                }
            }

            return bytesToHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm not available", e);
        }
    }

    private static String bytesToHex(byte[] bytes) {
        var hexChars = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hexChars.append(String.format("%02x", b));
        }
        return hexChars.toString();
    }
}
