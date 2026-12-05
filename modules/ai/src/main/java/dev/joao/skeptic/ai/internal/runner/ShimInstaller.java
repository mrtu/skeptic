package dev.joao.skeptic.ai.internal.runner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * Installs the replay shims ({@code ai/replay/shim.sh}) and the pre-flight canary script into
 * {@code <run>/control/bin} before launch. The files are written to a temporary name and moved into place,
 * mode 0755.
 */
public final class ShimInstaller {
    /** The CLIs that only exist as replay shims inside a run. */
    public static final List<String> CLIS = List.of("gh", "linear");

    private ShimInstaller() {}

    /** Writes {@code bin/gh} and {@code bin/linear}, replacing anything there. */
    public static void installShims(Path bin) throws IOException {
        String template = resource("/ai/replay/shim.sh");
        if (!template.contains("{{CLI}}")) {
            throw new IOException("shim template has no {{CLI}} placeholder");
        }
        for (String cli : CLIS) {
            write(bin.resolve(cli), template.replace("{{CLI}}", cli));
        }
    }

    /** Writes {@code bin/canary} for the pre-flight canary job. */
    public static void installCanary(Path bin) throws IOException {
        write(bin.resolve("canary"), resource("/ai/canary/canary.sh"));
    }

    private static void write(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling("." + target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static String resource(String name) throws IOException {
        try (InputStream in = ShimInstaller.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("missing resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
