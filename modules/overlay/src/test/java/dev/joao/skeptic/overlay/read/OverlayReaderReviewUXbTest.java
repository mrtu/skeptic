package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_CONTRACT;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CALCULATOR_FILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.overlay.OverlayNote;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.StringJoiner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cases from the wave UXb review of the overlay reader (F26-5). */
class OverlayReaderReviewUXbTest {
    private static final int MANY = 4_000;

    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    @Test
    void forSymbolIsNotEntriesTimesTheModulesFindings() {
        StringJoiner entries = new StringJoiner(",", "{\"symbols\": [", "]}");
        for (int i = 0; i < MANY; i++) {
            entries.add("{\"symbol\": \"io.example.polymon.overloads.Calculator#add\", \"file\": \"" + CALCULATOR_FILE
                    + "\", \"contract\": \"" + ADD_CONTRACT + "\", \"logic\": \"Step " + i + ".\"}");
        }
        StringJoiner findings = new StringJoiner(",", "{\"findings\": [", "]}");
        for (int i = 0; i < MANY; i++) {
            findings.add("{\"id\": \"F-" + i + "\", \"status\": \"reported\", \"summary\": \"Elsewhere.\","
                    + " \"symbol\": \"io.example.polymon.Other" + i + "#run()\"}");
        }
        findings.add("{\"id\": \"F-add\", \"status\": \"reported\", \"summary\": \"Overflows.\","
                + " \"symbol\": \"io.example.polymon.overloads.Calculator#add\"}");
        fixture.write("polymon/.ai/index.json", entries.toString());
        fixture.write("polymon/.ai/findings.json", findings.toString());
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).contains("polymon");

        // Every finding of the module checked against every entry took 10.7 s here
        List<OverlayNote> notes =
                assertTimeoutPreemptively(Duration.ofSeconds(2), () -> reader.forSymbol(ADD_INTS, fixture.overlay()));

        assertThat(notes).filteredOn(n -> n.kind().equals("logic")).hasSize(MANY);
        assertThat(notes)
                .filteredOn(n -> n.kind().equals("finding"))
                .singleElement()
                .satisfies(n -> assertThat(n.text()).startsWith("F-add "));
        assertThat(reader.symbol(ADD_INTS, fixture.overlay()))
                .hasSize(MANY)
                .allSatisfy(o ->
                        assertThat(o.findings()).extracting(OverlayFinding::id).containsExactly("F-add"));
    }
}
