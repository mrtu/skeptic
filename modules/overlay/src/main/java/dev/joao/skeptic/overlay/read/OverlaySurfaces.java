package dev.joao.skeptic.overlay.read;

import java.util.List;

/** The overlay's {@code route} and {@code gql-field} surfaces, for the entry point cross-check (DESIGN §9.5). */
public interface OverlaySurfaces {
    /** Every route and GraphQL field surface of every module, in module then file order. */
    List<OverlaySurface> surfaces();
}
