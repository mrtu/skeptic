/**
 * The GitHub review the user prepares in Skeptic and posts by hand (UX-5, UX §5): {@code GET} and {@code PUT
 * /api/prs/{n}/draft} and {@code POST /api/prs/{n}/draft/regenerate}. Nothing here writes to GitHub, holds a token or
 * runs {@code gh} (N2): the user copies the draft or opens GitHub.
 */
@NullMarked
package dev.joao.skeptic.app.api.drafts;

import org.jspecify.annotations.NullMarked;
