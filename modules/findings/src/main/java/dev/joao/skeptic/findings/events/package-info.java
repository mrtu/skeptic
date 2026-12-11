/**
 * The history of every finding (finding-threads §4): an append-only event log, one {@link
 * dev.joao.skeptic.findings.events.FindingEvent} per finding per change, attributed to who made it. Start at {@link
 * dev.joao.skeptic.findings.events.FindingEvents}.
 */
@NullMarked
package dev.joao.skeptic.findings.events;

import org.jspecify.annotations.NullMarked;
