/**
 * Typed annotations on code ({@code docs/design/code-refs-and-annotations.md} §3, §4): one shape for every item that
 * sits on code (findings, hints, GitHub threads, graph notes, flow steps, story nodes, stage notes, signals, overlay
 * notes and flags, proposal evidence), located by {@link dev.joao.skeptic.core.model.CodeRef}s, with a registry of
 * kinds ({@link dev.joao.skeptic.core.annotation.AnnotationKinds}) and one port per store
 * ({@link dev.joao.skeptic.core.annotation.AnnotationProvider}). The model is for locating and rendering: edits and
 * actions stay on each kind's own endpoints (§3.3).
 */
@NullMarked
package dev.joao.skeptic.core.annotation;

import org.jspecify.annotations.NullMarked;
