/**
 * Editor operations on a parsed review file. Each operation is pure: it takes a {@link
 * dev.joao.skeptic.reviewfile.ReviewFile} and returns a new one, replacing only the blocks it targets, so
 * the writer reproduces every other block byte for byte. Entry point: {@link
 * dev.joao.skeptic.reviewfile.edit.ReviewFileEditor}. DESIGN §7.8.
 */
@NullMarked
package dev.joao.skeptic.reviewfile.edit;

import org.jspecify.annotations.NullMarked;
