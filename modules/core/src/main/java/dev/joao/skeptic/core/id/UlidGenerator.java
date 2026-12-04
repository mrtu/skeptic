package dev.joao.skeptic.core.id;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Random;

/**
 * Generates ULIDs that sort in creation order, also within one millisecond: when the clock has not moved
 * on, the random part of the previous id is incremented. Thread-safe.
 */
public final class UlidGenerator {
    private final Clock clock;
    private final Random random;
    private long lastMillis = -1;
    private long randomHigh; // 16 bits
    private long randomLow; // 64 bits

    public UlidGenerator(Clock clock) {
        this(clock, new SecureRandom());
    }

    /** For tests: a seeded {@link Random} makes ids reproducible. */
    public UlidGenerator(Clock clock, Random random) {
        this.clock = clock;
        this.random = random;
    }

    public synchronized String next() {
        long millis = Math.max(clock.millis(), lastMillis);
        if (millis == lastMillis) {
            randomLow++;
            if (randomLow == 0) {
                randomHigh = (randomHigh + 1) & 0xFFFF;
                if (randomHigh == 0) {
                    millis++; // random part overflowed, borrow the next millisecond
                }
            }
        } else {
            randomHigh = random.nextInt(1 << 16);
            randomLow = random.nextLong();
        }
        lastMillis = millis;
        return encode(millis, randomHigh, randomLow);
    }

    private static String encode(long millis, long high, long low) {
        char[] out = new char[26];
        for (int i = 9; i >= 0; i--) {
            out[i] = Ulid.ALPHABET[(int) (millis & 31)];
            millis >>>= 5;
        }
        // 80 random bits: high (16) then low (64), written as 16 characters of 5 bits
        for (int i = 25; i >= 10; i--) {
            out[i] = Ulid.ALPHABET[(int) (low & 31)];
            low = (low >>> 5) | ((high & 31) << 59);
            high >>>= 5;
        }
        return new String(out);
    }
}
