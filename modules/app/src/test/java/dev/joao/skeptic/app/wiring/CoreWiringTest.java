package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class CoreWiringTest {

    @Autowired
    Clock clock;

    @Autowired
    UlidGenerator ulidGenerator;

    @Test
    void clockIsWired() {
        assertThat(clock).isNotNull();
        assertThat(clock.millis()).isGreaterThan(0);
    }

    @Test
    void ulidGeneratorIsWired() {
        assertThat(ulidGenerator).isNotNull();

        // Generate a ULID and verify format
        String ulid = ulidGenerator.next();
        assertThat(ulid).hasSize(26).matches("[0-9A-HJKMNP-TV-Z]{26}");
    }

    @Test
    void ulidsAreUnique() {
        // Generate multiple ULIDs and verify they're unique
        String ulid1 = ulidGenerator.next();
        String ulid2 = ulidGenerator.next();
        String ulid3 = ulidGenerator.next();

        assertThat(ulid1).isNotEqualTo(ulid2).isNotEqualTo(ulid3);
        assertThat(ulid2).isNotEqualTo(ulid3);
    }

    @Test
    void ulidsAreOrdered() {
        // ULIDs generated in sequence should be ordered
        String ulid1 = ulidGenerator.next();
        String ulid2 = ulidGenerator.next();

        assertThat(ulid1).isLessThan(ulid2);
    }
}
