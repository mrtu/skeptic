package dev.joao.skeptic.findings.internal;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.joao.skeptic.findings.Promoter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

/** Atomic file promotion with byte-compare and conflict detection. */
public final class PromoterImpl implements Promoter {

    @Override
    public PromotionResult promote(byte[] staged, Path target, Optional<byte[]> previousBytes) {
        try {
            // Never follow symlinks
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(target)) {
                throw new IllegalArgumentException("Target is a symlink, refusing to promote: " + target);
            }

            // Read current target bytes
            Optional<byte[]> currentBytes = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                    ? Optional.of(Files.readAllBytes(target))
                    : Optional.empty();

            // Check if current matches previous
            boolean matches = previousBytes.isPresent() == currentBytes.isPresent()
                    && (previousBytes.isEmpty() || Arrays.equals(previousBytes.get(), currentBytes.get()));

            if (!matches) {
                // Conflict: target changed since job started
                String diff = buildThreeWayDiff(previousBytes, currentBytes, Optional.of(staged));
                return new PromotionResult.Conflict(diff);
            }

            // Write to temporary file in same directory
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = (parent != null ? parent : Path.of(".")).resolve(".skeptic-promote-" + UUID.randomUUID());

            try {
                Files.write(temp, staged);
                // Atomic move over target
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return new PromotionResult.Success();
            } catch (Exception e) {
                // Clean up temp file on failure
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanupEx) {
                    // Ignore cleanup failure
                }
                throw e;
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to promote file: " + target, e);
        }
    }

    private String buildThreeWayDiff(Optional<byte[]> previous, Optional<byte[]> current, Optional<byte[]> staged) {
        StringBuilder diff = new StringBuilder();
        diff.append("Three-way conflict:\n\n");

        diff.append("=== PREVIOUS (at job start) ===\n");
        if (previous.isPresent()) {
            diff.append(new String(previous.get(), UTF_8));
        } else {
            diff.append("(file was absent)\n");
        }

        diff.append("\n=== CURRENT (now) ===\n");
        if (current.isPresent()) {
            diff.append(new String(current.get(), UTF_8));
        } else {
            diff.append("(file is absent)\n");
        }

        diff.append("\n=== STAGED (what we tried to write) ===\n");
        if (staged.isPresent()) {
            diff.append(new String(staged.get(), UTF_8));
        } else {
            diff.append("(no staged content)\n");
        }

        return diff.toString();
    }
}
