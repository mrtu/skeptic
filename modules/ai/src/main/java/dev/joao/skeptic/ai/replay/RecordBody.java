package dev.joao.skeptic.ai.replay;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.joao.skeptic.ai.internal.replay.RecordKey;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A body in a replay record: stdout, stderr or stdin.
 *
 * <p>Format: {@code {"text": "..."}} for valid UTF-8 under 64 KiB, {@code {"b64": "..."}} for other
 * bytes under 64 KiB, {@code {"blob": "<sha256>"}} for larger bodies stored under {@code blobs/}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecordBody(
        @Nullable @JsonProperty("text") String text,
        @Nullable @JsonProperty("b64") String b64,
        @Nullable @JsonProperty("blob") String blob) {

    private static final int BLOB_THRESHOLD = 64 * 1024;

    @JsonCreator
    public RecordBody {}

    /**
     * Creates a body from bytes. Uses text if valid UTF-8 without control bytes other than tab, CR and LF, and under 64 KiB, b64 if under 64 KiB, blob otherwise.
     */
    public static RecordBody of(byte[] bytes) {
        if (bytes.length >= BLOB_THRESHOLD) {
            return new RecordBody(null, null, RecordKey.sha256Hex(bytes));
        }

        // The shim decodes text bodies in awk, which cannot print NUL. Other control bytes go to b64 too
        if (isValidUtf8(bytes) && !hasControlBytes(bytes)) {
            return new RecordBody(new String(bytes, StandardCharsets.UTF_8), null, null);
        } else {
            return new RecordBody(null, Base64.getEncoder().encodeToString(bytes), null);
        }
    }

    /** Creates a body from a blob SHA-256. */
    public static RecordBody blob(String sha256) {
        return new RecordBody(null, null, sha256);
    }

    /** Returns the blob SHA-256 if this is a blob body, otherwise empty. */
    public Optional<String> getBlobSha256() {
        return Optional.ofNullable(blob);
    }

    /** Returns the bytes of this body. For blob bodies, the caller must read from the blob file. */
    public byte[] bytes() {
        if (text != null) {
            return text.getBytes(StandardCharsets.UTF_8);
        } else if (b64 != null) {
            return Base64.getDecoder().decode(b64);
        } else {
            throw new IllegalStateException("blob body must be resolved from file");
        }
    }

    private static boolean hasControlBytes(byte[] bytes) {
        for (byte b : bytes) {
            if (b >= 0 && b < 0x20 && b != '\n' && b != '\t' && b != '\r') {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidUtf8(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        try {
            decoder.decode(ByteBuffer.wrap(bytes));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }
}
