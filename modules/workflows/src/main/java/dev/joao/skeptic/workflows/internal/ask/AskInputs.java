package dev.joao.skeptic.workflows.internal.ask;

import dev.joao.skeptic.ai.rundir.AskSpec;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What an ask's {@code context/} files are made of (finding-threads §2.2), read from the findings store: the finding
 * with its fields, its anchors carried to the head the job pinned with their state, the changes its history records,
 * and the thread up to the message the job answers. Every text stays as stored: the run directory builder quotes it as
 * data.
 */
public final class AskInputs {
    /** The most history events {@code finding.md} lists, newest kept. */
    public static final int MAX_CHANGES = 20;

    private AskInputs() {}

    /**
     * The finding as {@code finding.md} shows it.
     *
     * @param stored its text as the review file last had it, which wins over the history's
     * @param history its events, newest first: the latest snapshot gives the fields of a finding never in the file
     *     (a draft, a user's), the rest are its changes
     */
    public static AskSpec.Finding finding(
            FindingView view,
            Optional<FindingText> stored,
            List<FindingEvent> history,
            AnchorService anchors,
            Heads pinned) {
        Optional<FindingSnapshot> latest =
                history.stream().flatMap(e -> e.after().stream()).findFirst();
        return new AskSpec.Finding(
                view.key(),
                view.fileId(),
                view.severity(),
                view.status(),
                stored.map(FindingText::title).orElse(view.title()),
                fields(stored, latest),
                anchors(view.anchors(), anchors, pinned),
                changes(history));
    }

    private static List<AskSpec.Field> fields(Optional<FindingText> stored, Optional<FindingSnapshot> latest) {
        List<AskSpec.Field> out = new ArrayList<>();
        if (stored.isPresent()) {
            FindingText t = stored.get();
            add(out, "Where", Optional.of(t.where()));
            add(out, "What", Optional.of(t.what()));
            add(out, "Failure", t.failure());
            add(out, "Rule", Optional.of(t.rule()));
            return out;
        }
        if (latest.isPresent()) {
            FindingSnapshot s = latest.get();
            add(out, "Where", s.where());
            add(out, "What", s.what());
            add(out, "Failure", s.failure());
            add(out, "Rule", s.rule());
        }
        return out;
    }

    private static void add(List<AskSpec.Field> out, String name, Optional<String> value) {
        value.filter(v -> !v.isBlank()).ifPresent(v -> out.add(new AskSpec.Field(name, v)));
    }

    /**
     * Each anchor carried to the pinned head (a {@code BASE} one to the merge-base), with where it stands: {@code
     * MAPPED} or {@code MOVED} and the lines it came from, at the head, so {@code code.md} shows it. A {@code LOST}
     * one stays at its own commit, which {@code code.md} says to read with the tools.
     */
    static List<AskSpec.Anchor> anchors(List<Anchor> stored, AnchorService anchors, Heads pinned) {
        List<AskSpec.Anchor> out = new ArrayList<>();
        for (Anchor a : stored) {
            RemappedAnchor r = anchors.remap(a, pinned);
            if (r.status() == AnchorStatus.LOST || r.after().isEmpty()) {
                out.add(new AskSpec.Anchor(
                        a.role(),
                        a.side(),
                        a.path(),
                        a.lines(),
                        a.commit(),
                        Optional.of("LOST at this head"
                                + r.lostBecause().map(b -> " (" + b + ")").orElse(""))));
                continue;
            }
            Anchor at = r.after().get().anchor();
            boolean same = at.commit().equals(a.commit())
                    && at.path().equals(a.path())
                    && at.lines().equals(a.lines());
            out.add(new AskSpec.Anchor(
                    a.role(),
                    at.side(),
                    at.path(),
                    at.lines(),
                    at.commit(),
                    Optional.of(
                            same
                                    ? r.status().name()
                                    : r.status() + " from " + a.path().value() + ":" + a.lines() + " at "
                                            + a.commit().hex())));
        }
        return out;
    }

    /** The finding's history, oldest first, its thread's messages left out ({@code thread.md} has them). */
    static List<String> changes(List<FindingEvent> history) {
        List<FindingEvent> shown = history.stream()
                .filter(e -> e.operation() != EventOperation.MESSAGE_POSTED)
                .limit(MAX_CHANGES)
                .toList();
        List<String> out = new ArrayList<>();
        for (int i = shown.size() - 1; i >= 0; i--) {
            FindingEvent e = shown.get(i);
            out.add(e.at() + " " + e.operation() + " by " + e.actor().kind()
                    + e.head().map(h -> " at " + h.hex()).orElse("")
                    + e.reason().map(r -> ": " + r).orElse(""));
        }
        return out;
    }

    /**
     * The thread up to {@code request}, the message the job answers: every message before it, oldest first. The
     * builder keeps the latest that fit {@code thread.md} and counts the rest.
     */
    public static AskSpec.Conversation conversation(List<ThreadMessage> thread, ThreadMessage request) {
        List<AskSpec.Message> earlier = new ArrayList<>();
        for (ThreadMessage m : thread) {
            if (m.id().equals(request.id())) {
                break;
            }
            earlier.add(message(m));
        }
        return new AskSpec.Conversation(earlier, 0, message(request));
    }

    private static AskSpec.Message message(ThreadMessage m) {
        AskSpec.Author author = switch (m.author().kind()) {
            case USER -> AskSpec.Author.USER;
            case AGENT -> AskSpec.Author.AGENT;
            case SYSTEM -> AskSpec.Author.SYSTEM;
        };
        return new AskSpec.Message(m.id(), author, m.author().by(), m.createdAt(), m.text(), m.context());
    }
}
