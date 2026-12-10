package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.testing.OverlayQueryContract;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** The reader over a copy of {@code fixtures/overlay} passes the contract. */
class OverlayReaderContractTest extends OverlayQueryContract {
    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    @Override
    protected OverlayQuery overlay() {
        return fixture.reader();
    }

    @Override
    protected OverlayQuery noOverlay() {
        return new OverlayReader(tempDir.resolve("no-such-checkout"), fixture.objects, fixture.facts, fixture.clock);
    }

    @Override
    protected CommitSha overlayCommit() {
        return fixture.overlay();
    }

    @Override
    protected CommitSha changedCommit() {
        return fixture.changed();
    }

    @Override
    protected CommitSha unindexedCommit() {
        return fixture.other();
    }
}
