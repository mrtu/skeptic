/**
 * The PR poller (APP-7, DESIGN §5.4): every 10 minutes by the clock, the PRs whose review is requested from the user,
 * and a sync at poller priority for each new head. Read-only on GitHub, off unless {@code skeptic.poller.enabled}.
 */
@NullMarked
package dev.joao.skeptic.app.poller;

import org.jspecify.annotations.NullMarked;
