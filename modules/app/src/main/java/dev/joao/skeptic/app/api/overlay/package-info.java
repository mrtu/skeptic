/**
 * The overlay write-back proposals over REST (APP-7, DESIGN §10, §13): list, approve, reject, edit, replace, and the
 * user's own flows. Approving enqueues {@code OVERLAY_APPLY}, nothing here writes to the overlay.
 */
@NullMarked
package dev.joao.skeptic.app.api.overlay;

import org.jspecify.annotations.NullMarked;
