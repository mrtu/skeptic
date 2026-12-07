/**
 * The {@code review} job (DESIGN §7): run directory, MCP token, {@code claude} run, then head check, lint, one
 * repair, parse, merge and promote. See {@code modules/workflows/README.md}.
 */
@NullMarked
package dev.joao.skeptic.workflows.review;

import org.jspecify.annotations.NullMarked;
