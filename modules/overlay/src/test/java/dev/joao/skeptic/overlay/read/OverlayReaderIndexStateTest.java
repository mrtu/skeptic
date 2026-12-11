package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The join when the index is not usable: busy, or still indexing the viewed commit. */
class OverlayReaderIndexStateTest {
    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    /** The fixture's facts, with {@code snapshot} and {@code status} replaced. */
    private CodeFacts facts(boolean busy, IndexStatus.State state) {
        CodeFacts delegate = fixture.facts;
        return (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (busy && method.getName().equals("snapshot")) {
                        throw new IndexBusyException("busy", new IllegalStateException());
                    }
                    if (method.getName().equals("status")) {
                        return Optional.of(new IndexStatus(fixture.overlay(), state, 1, 1.0, Map.of()));
                    }
                    if (method.getName().equals("snapshot")) {
                        @SuppressWarnings("unchecked")
                        var query = (java.util.function.Function<CodeFacts, Object>) args[0];
                        return query.apply((CodeFacts) proxy);
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @Test
    void aReadyIndexJoinsThroughTheIndex() {
        OverlayReader reader = new OverlayReader(
                fixture.checkout, fixture.objects, facts(false, IndexStatus.State.READY), fixture.clock);
        assertThat(reader.symbol(ADD_INTS, fixture.overlay()).getFirst().join()).isEqualTo(JoinKind.INDEX);
    }

    @Test
    void aBusyIndexFallsBackToTheName() {
        OverlayReader reader = new OverlayReader(
                fixture.checkout, fixture.objects, facts(true, IndexStatus.State.READY), fixture.clock);
        SymbolOverlay add = reader.symbol(ADD_INTS, fixture.overlay()).getFirst();
        assertThat(add.join()).isEqualTo(JoinKind.NAME);
        assertThat(add.ambiguous()).isFalse();
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .as("contract, logic and flag. A finding needs the index's lines")
                .extracting(dev.joao.skeptic.core.overlay.OverlayNote::kind)
                .containsExactly("contract", "logic", "flag");
    }

    @Test
    void aCommitStillIndexingFallsBackToTheName() {
        OverlayReader reader = new OverlayReader(
                fixture.checkout, fixture.objects, facts(false, IndexStatus.State.INDEXING), fixture.clock);
        assertThat(reader.symbol(ADD_INTS, fixture.overlay()).getFirst().join()).isEqualTo(JoinKind.NAME);
    }
}
