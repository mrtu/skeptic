/**
 * The {@code export} job (DESIGN §5.1, §7.8): writes a PR's pending edits into its review file through the findings
 * module's exporter, under the per-PR writer lock, and the export that runs at the start of a review so the agent sees
 * the user's decisions in the file. See {@code modules/workflows/README.md}.
 */
@NullMarked
package dev.joao.skeptic.workflows.export;

import org.jspecify.annotations.NullMarked;
