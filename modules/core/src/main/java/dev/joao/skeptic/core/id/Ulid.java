package dev.joao.skeptic.core.id;

import java.time.Instant;
import java.util.regex.Pattern;

/** ULID helpers: 26 Crockford base32 characters, 48-bit millisecond time then 80 random bits. */
public final class Ulid {
    static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final Pattern FORMAT = Pattern.compile("[0-7][0-9A-HJKMNP-TV-Z]{25}");

    private Ulid() {}

    public static boolean isValid(String text) {
        return FORMAT.matcher(text).matches();
    }

    /** The creation time encoded in a valid ULID. */
    public static Instant timestamp(String ulid) {
        if (!isValid(ulid)) {
            throw new IllegalArgumentException("not a ULID: " + ulid);
        }
        long millis = 0;
        for (int i = 0; i < 10; i++) {
            millis = (millis << 5) | decode(ulid.charAt(i));
        }
        return Instant.ofEpochMilli(millis);
    }

    private static int decode(char c) {
        for (int i = 0; i < ALPHABET.length; i++) {
            if (ALPHABET[i] == c) {
                return i;
            }
        }
        throw new IllegalArgumentException("bad ULID character: " + c);
    }
}
