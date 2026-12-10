package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@code job_event.detail} (UX-4): stored as JSON of at most 2 KB, read back equal, sent to listeners. */
class JobEventDetailTest {

    private TestDatabase db;
    private MutableClock clock;
    private JobEventsImpl events;
    private JobId jobId;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(JobsModule.SCHEMA);
        clock = new MutableClock();
        events = new JobEventsImpl(db.dataSource(), clock);
        jobId = JobId.of(new UlidGenerator(clock, new Random(7)).next());
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, params_json, params_hash, status, priority, created_at)
                        VALUES (?, 'REVIEW', '{}', 'hash', 'RUNNING', 1, ?)
                        """)
                .param(jobId.value())
                .param(clock.instant().toString())
                .update();
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private static Map<String, Object> step() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("turn", 3);
        detail.put("kind", "TOOL");
        detail.put("tool", "Read");
        detail.put("target", "src/Main.java <b>é</b> \"quoted\"");
        detail.put("tokensIn", 12_345_678_901L);
        detail.put("costUsd", 0.001635275);
        detail.put("estimated", true);
        return detail;
    }

    @Test
    void aDetailIsStoredAndReadBackEqualInOrder() {
        List<JobEvent> heard = new CopyOnWriteArrayList<>();
        events.subscribe(heard::add);

        JobEvent emitted = events.emit(jobId, "tool-use", "Read", Optional.of(step()), OptionalLong.of(42));

        Map<String, Object> expected = new LinkedHashMap<>(step());
        expected.put("turn", 3L);
        assertThat(emitted.detail()).contains(expected);
        assertThat(heard).singleElement().satisfies(e -> assertThat(e.detail()).contains(expected));
        JobEvent read = events.after(jobId, 0).getFirst();
        assertThat(read).isEqualTo(emitted);
        assertThat(read.detail().orElseThrow().keySet())
                .containsExactly("turn", "kind", "tool", "target", "tokensIn", "costUsd", "estimated");
        assertThat(events.latest(jobId, 1)).containsExactly(emitted);
        assertThat(db.jdbc()
                        .sql("SELECT detail FROM job_event WHERE job_id = ?")
                        .param(jobId.value())
                        .query(String.class)
                        .single())
                .startsWith("{\"turn\":3,\"kind\":\"TOOL\"");
    }

    @Test
    void anEventWithoutADetailHasNone() {
        events.emit(jobId, "started", "Job started");
        events.emit(jobId, "usage", "u", Optional.empty(), OptionalLong.empty());

        assertThat(events.after(jobId, 0))
                .allSatisfy(e -> assertThat(e.detail()).isEmpty());
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM job_event WHERE detail IS NULL")
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void aDetailOverTwoKilobytesIsRefusedAndNothingIsStored() {
        // 1,000 two-byte characters plus the key and quotes: over 2,048 bytes, under 2,048 characters
        Map<String, Object> big = Map.of("target", "é".repeat(1_020));

        assertThatThrownBy(() -> events.emit(jobId, "tool-use", "Read", Optional.of(big), OptionalLong.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2048");
        assertThat(events.after(jobId, 0)).isEmpty();

        // Exactly 2,048 bytes fits
        Map<String, Object> fits = Map.of("t", "é".repeat(1_020));
        assertThat(events.emit(jobId, "tool-use", "Read", Optional.of(fits), OptionalLong.empty())
                        .detail())
                .isPresent();
        assertThat(events.after(jobId, 0))
                .singleElement()
                .satisfies(e -> assertThat(e.detail()).contains(fits));
        assertThat(db.jdbc()
                        .sql("SELECT detail FROM job_event WHERE job_id = ?")
                        .param(jobId.value())
                        .query(String.class)
                        .single()
                        .getBytes(StandardCharsets.UTF_8))
                .hasSize(JobEventsImpl.MAX_DETAIL_BYTES);
    }

    @Test
    void theColumnRefusesADetailOverTwoKilobytesWrittenAroundTheStore() {
        assertThatThrownBy(() -> db.jdbc()
                        .sql("""
                                INSERT INTO job_event (job_id, sequence, at, type, summary, detail)
                                VALUES (?, 1, ?, 'x', 'x', ?)
                                """)
                        .param(jobId.value())
                        .param(clock.instant().toString())
                        .param("{\"t\":\"" + "x".repeat(2_050) + "\"}")
                        .update())
                .hasMessageContaining("CHECK");
    }

    @Test
    void valuesOtherThanPlainOnesAreRefused() {
        for (Object bad : List.of(new BigDecimal("1.5"), List.of("a"), Map.of("a", 1), Double.NaN)) {
            Map<String, Object> detail = Map.of("value", bad);
            assertThatThrownBy(() -> events.emit(jobId, "x", "x", Optional.of(detail), OptionalLong.empty()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> JobEvent.checkedDetail(Map.of("", "v"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(events.after(jobId, 0)).isEmpty();
    }

    @Test
    void aStoredDetailThatIsNotAFlatObjectIsDroppedAndTheEventKept() {
        List<String> stored = new ArrayList<>(List.of("[1,2]", "{\"a\":{\"b\":1}}", "not json", "{\"a\":null}"));
        for (int i = 0; i < stored.size(); i++) {
            db.jdbc()
                    .sql("""
                            INSERT INTO job_event (job_id, sequence, at, type, summary, detail)
                            VALUES (?, ?, ?, 'x', 'kept', ?)
                            """)
                    .param(jobId.value())
                    .param(i + 1)
                    .param(clock.instant().toString())
                    .param(stored.get(i))
                    .update();
        }

        assertThat(events.after(jobId, 0)).hasSize(4).allSatisfy(e -> {
            assertThat(e.summary()).isEqualTo("kept");
            assertThat(e.detail()).isEmpty();
        });
    }

    @Test
    void theRecordingFakeKeepsDetailsAndOtherImplementationsDropThem() {
        RecordingJobEvents recording = new RecordingJobEvents(clock);
        JobEvent kept = recording.emit(jobId, "tool-use", "Read", Optional.of(step()), OptionalLong.empty());
        assertThat(kept.detail()).isPresent();
        assertThat(recording.events()).containsExactly(kept);

        List<JobEvent> plain = new ArrayList<>();
        JobEvents withoutDetails = (job, type, summary, offset) -> {
            JobEvent event = new JobEvent(job, plain.size() + 1L, clock.instant(), type, summary, offset);
            plain.add(event);
            return event;
        };
        assertThat(withoutDetails
                        .emit(jobId, "tool-use", "Read", Optional.of(step()), OptionalLong.empty())
                        .detail())
                .isEmpty();
        assertThatThrownBy(() -> withoutDetails.emit(
                        jobId, "x", "x", Optional.of(Map.of("v", new Object())), OptionalLong.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
