package dev.joao.skeptic.ai.internal.replay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The lookup key for a replay record: {@code sha256_hex(cli + "\0" + argv[0] + "\0" + argv[1] + … + "\0" +
 * stdin_sha256_or_empty)}.
 */
public final class RecordKey {

    /**
     * Computes the key for a CLI call.
     *
     * @param cli "gh" or "linear"
     * @param argv arguments after the executable name
     * @param stdin stdin bytes if the call read stdin, otherwise null
     */
    public static String of(String cli, List<String> argv, byte @Nullable [] stdin) {
        MessageDigest digest = sha256();
        digest.update(cli.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);

        for (String arg : argv) {
            digest.update(arg.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }

        if (stdin != null && stdin.length > 0) {
            digest.update(sha256Hex(stdin).getBytes(StandardCharsets.UTF_8));
        }

        return HexFormat.of().formatHex(digest.digest());
    }

    /** Returns the SHA-256 hex of bytes. */
    public static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 not available", e);
        }
    }

    private RecordKey() {}
}
