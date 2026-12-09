/**
 * The {@code index} job (WF-4, DESIGN §5.1, §9.1, §9.2).
 *
 * <ul>
 *   <li>{@link dev.joao.skeptic.workflows.index.IndexHandler}: exports a commit from the main clone's objects into
 *       {@code <run root>/<job id>}, indexes it into {@code index.db} and deletes the directory. Stages {@code export}
 *       and {@code index}.
 *   <li>{@link dev.joao.skeptic.workflows.index.IndexSettings}: where the index runs. The app runs it in a child JVM
 *       capped by {@code -Xmx} ({@link dev.joao.skeptic.workflows.index.IndexLauncher} is the child's side).
 *   <li>{@link dev.joao.skeptic.workflows.index.IndexScheduler}: enqueues the head and merge-base of each successful
 *       sync, and nightly master's tip and the open PRs not indexed yet.
 *   <li>{@link dev.joao.skeptic.workflows.index.IndexPruner}: deletes the indexed commits outside the keep-set.
 * </ul>
 */
@NullMarked
package dev.joao.skeptic.workflows.index;

import org.jspecify.annotations.NullMarked;
