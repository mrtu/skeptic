package dev.joao.skeptic.core.id;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class UlidGeneratorTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-03-04T05:06:07.089Z"));

    @Test
    void encodesTheTimestamp() {
        String id = new UlidGenerator(clock).next();
        assertThat(Ulid.isValid(id)).isTrue();
        assertThat(Ulid.timestamp(id)).isEqualTo(clock.instant());
    }

    @Test
    void idsSortInCreationOrderWithinAndAcrossMilliseconds() {
        UlidGenerator gen = new UlidGenerator(clock, new Random(1));
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            ids.add(gen.next());
            if (i % 100 == 0) {
                clock.advance(Duration.ofMillis(1));
            }
        }
        assertThat(ids).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void aClockGoingBackwardsDoesNotBreakOrder() {
        UlidGenerator gen = new UlidGenerator(clock, new Random(2));
        String first = gen.next();
        clock.advance(Duration.ofSeconds(-5));
        assertThat(gen.next()).isGreaterThan(first);
    }

    @Test
    void rejectsMalformedIds() {
        assertThat(Ulid.isValid("01ARZ3NDEKTSV4RRFFQ69G5FAV")).isTrue();
        assertThat(Ulid.isValid("01ARZ3NDEKTSV4RRFFQ69G5FAU")).isFalse(); // U is not in the alphabet
        assertThat(Ulid.isValid("81ARZ3NDEKTSV4RRFFQ69G5FAV")).isFalse(); // overflows 48 bits
        assertThat(Ulid.isValid("01arz3ndektsv4rrffq69g5fav")).isFalse();
    }
}
