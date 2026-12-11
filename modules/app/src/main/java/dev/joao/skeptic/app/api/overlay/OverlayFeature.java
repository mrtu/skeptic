package dev.joao.skeptic.app.api.overlay;

import java.util.Optional;

/**
 * Whether the app reads the overlay and stores proposals, and whether WF-6 could write them back, each with the reason
 * when it is off. Decided once at start-up by {@code OverlayWiring} from {@code skeptic.overlay.*}, for
 * {@code /api/meta} and the overlay endpoints to say why.
 *
 * @param off why the overlay is off (no reader, no proposal store, no overlay notes), empty when it is on
 * @param writesOff why the write-back commands can't be built, empty when they can
 */
public record OverlayFeature(Optional<String> off, Optional<String> writesOff) {

    /** The overlay off for {@code reason}, and so its writes. */
    public static OverlayFeature off(String reason) {
        return new OverlayFeature(Optional.of(reason), Optional.of(reason));
    }

    /** Reader and proposal store on. */
    public boolean on() {
        return off.isEmpty();
    }

    /** The write-back commands configured too. */
    public boolean writes() {
        return on() && writesOff.isEmpty();
    }
}
