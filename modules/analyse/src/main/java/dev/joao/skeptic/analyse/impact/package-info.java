/**
 * Impact (DESIGN §6.4): for each changed symbol, its callers, the entry points it is reached from, its callees, its
 * call-graph diff, the tests that reach it, overlay notes and the cross-cutting marker. {@link
 * dev.joao.skeptic.analyse.impact.ImpactAnalyser} reads the index in one snapshot, and every answer says how complete
 * it is ({@link dev.joao.skeptic.analyse.impact.Coverage}), so an index that could not answer never reads as
 * "nothing". See {@code modules/analyse/README.md}.
 */
@NullMarked
package dev.joao.skeptic.analyse.impact;

import org.jspecify.annotations.NullMarked;
