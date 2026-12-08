package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.findings.internal.anchors.AnchorServiceImpl;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Anchors for findings that are only in the review file, and remapping of anchors to new heads (DESIGN §7.7 step 5,
 * §7.8). Reads git only: it stores nothing, so the merger and the store decide what to persist.
 *
 * <p>Every anchor it returns is derived ({@link Anchor#derived()}), carries the text of its lines, and is pinned to
 * the target {@link Heads}: {@code HEAD} anchors at the head, {@code BASE} anchors (lines of a file the PR deletes) at
 * the merge-base.
 */
public interface AnchorService {

    /**
     * Derives the anchors of a finding the agent did not submit, from its {@code Where}.
     *
     * <ol>
     *   <li>The log entry where the finding's block last changed is found ({@link #lastChange}). Its head is the
     *       commit the {@code Where} line numbers refer to.
     *   <li>Each location's path is resolved among the files the PR changed at that head ({@link
     *       PathResolution#within}). A path with a {@code /} that is not changed but exists at that head resolves to
     *       itself, so a related anchor in unchanged code still counts. A bare name never resolves outside the
     *       changed files.
     *   <li>Each range is anchored at that head, then remapped to {@code current} when that head is older. When that
     *       head cannot be read ({@link WhereAnchors.Basis#ENTRY_NOT_FOUND}), or git fails on a file, the ranges are
     *       {@code LOST} with no anchor rather than guessed at the current head.
     * </ol>
     *
     * <p>The log does not record a {@code Where} rewritten by a re-review, only {@code previous} does. A {@code Where}
     * rewritten two or more passes ago is therefore read at the head where the finding was raised, regressed or
     * reopened, which can be wrong. A caller that stored anchors for the finding when its {@code Where} last changed
     * should {@link #remap} those instead, and derive anew only when {@code previous} has another {@code Where}.
     *
     * @param finding the finding as the current file has it
     * @param log the current file's log entries, newest first, as {@link ReviewFileView#logEntries()} lists them
     * @param previous the same finding in the file as it was before this run ({@code previous.md}), if it was there
     * @param current the heads the review was pinned to
     */
    WhereAnchors anchorFromFile(Finding finding, List<LogEntry> log, Optional<Finding> previous, Heads current);

    /** {@link #anchorFromFile(Finding, List, Optional, Heads)} with the log and previous finding taken from views. */
    default WhereAnchors anchorFromFile(
            Finding finding, ReviewFileView file, Optional<ReviewFileView> previous, Heads current) {
        Optional<Finding> before = previous.flatMap(p ->
                p.findings().stream().filter(f -> f.id().equals(finding.id())).findFirst());
        return anchorFromFile(finding, file.logEntries(), before, current);
    }

    /**
     * The log entry where the finding's block last changed, so its {@code Where} refers to that entry's head. Empty
     * when the log has no row for the finding, which means the current head.
     *
     * <p>A block changes when the finding is raised (its first row), when it is regressed or reopened (a row that
     * keeps it open after one that did not), and in the newest entry when its {@code Where} differs from {@code
     * previous}. A row that only keeps it open, as a re-review or a rebase carries it forward, is not a change.
     *
     * @param log newest first
     */
    Optional<LogEntry> lastChange(Finding finding, List<LogEntry> log, Optional<Finding> previous);

    /**
     * Carries one anchor to {@code to} with {@link LineMapper}: a {@code HEAD} anchor from its commit to {@code
     * to.head()}, a {@code BASE} anchor to {@code to.mergeBase()}. The text at the target must hash to the anchor's
     * {@link Anchor#quotedSha256()}, or it is lost. A git failure (a timeout, a diff over the cap) loses this anchor
     * only, and never throws.
     */
    RemappedAnchor remap(Anchor anchor, Heads to);

    /** {@link #remap(Anchor, Heads)} for each anchor, in order. The service reads each target file once. */
    default List<RemappedAnchor> remap(List<Anchor> anchors, Heads to) {
        return anchors.stream().map(a -> remap(a, to)).toList();
    }

    /**
     * Remaps every anchor of a PR to a new head, for example keyed by finding. Keeps the map's iteration order. Roles
     * are kept: when a primary anchor is lost the caller decides whether a related one takes its place. Each target
     * file is read once, and a git failure loses only the anchors it touches.
     */
    <K> Map<K, List<RemappedAnchor>> remapAll(Map<K, List<Anchor>> anchors, Heads to);

    /** The service over the main clone's objects, PR diffs and line mapping. */
    static AnchorService create(GitObjects git, DiffSource diffs, LineMapper lines) {
        return new AnchorServiceImpl(git, diffs, lines);
    }
}
