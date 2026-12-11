package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code test-disabled}: an {@code @Disabled} or {@code @Ignore} (the rules' {@code disablingAnnotations}) on an
 * added line of Java code. One the same file's diff removes is taken as moved, not added. Diff only.
 */
public final class TestDisabledDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.TEST_DISABLED;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        Members members = new Members(context);
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> head = file.headPath();
            if (head.isEmpty() || !head.get().isJava() || notes.full()) {
                continue;
            }
            HeadLines lines = HeadLines.of(file);
            if (lines.added().isEmpty()) {
                continue;
            }
            Map<String, Integer> removed = removed(file, context.rules());
            for (Chunks.Chunk chunk : Chunks.of(sources, notes, context.head().commit(), head.get(), lines)) {
                for (Annotation a : annotations(chunk.text(), context.rules())) {
                    int line = chunk.headLine(a.line());
                    if (!lines.isAdded(line)) {
                        continue;
                    }
                    String simple = a.name().substring(a.name().lastIndexOf('.') + 1);
                    int left = removed.getOrDefault(simple, 0);
                    if (left > 0) {
                        removed.put(simple, left - 1);
                        continue;
                    }
                    notes.add(context.signal(
                            kind(),
                            members.around(head.get(), line),
                            head,
                            OptionalInt.of(line),
                            Quote.of("@" + a.name())
                                    + " added: check why the test is switched off and whether that is tracked"));
                }
            }
        }
        return notes.detection();
    }

    /** A disabling annotation at a 1-based line of lexed text. */
    record Annotation(String name, int line) {}

    /** The disabling annotations in the code of lexed text. */
    static List<Annotation> annotations(JavaText text, SignalRules rules) {
        List<Annotation> out = new ArrayList<>();
        int n = text.length();
        for (int i = 0; i < n; i++) {
            if (text.code(i) != '@') {
                continue;
            }
            int start = text.skipSpace(i + 1, n);
            int end = start;
            while (end < n && (JavaText.isWord(text.code(end)) || text.code(end) == '.')) {
                end++;
            }
            if (end == start) {
                continue;
            }
            String name = text.code(start, end);
            if (rules.isDisablingAnnotation(name)) {
                out.add(new Annotation(name, text.lineOf(i)));
            }
            i = end - 1;
        }
        return out;
    }

    /** How many disabling annotations the diff removes from the file, by simple name. Each line is lexed alone. */
    private static Map<String, Integer> removed(FileDiff file, SignalRules rules) {
        Map<String, Integer> out = new HashMap<>();
        for (Hunk hunk : file.hunks()) {
            for (DiffLine line : hunk.lines()) {
                if (line.kind() != DiffLine.Kind.REMOVED || line.text().indexOf('@') < 0) {
                    continue;
                }
                for (Annotation a : annotations(JavaText.of(line.text()), rules)) {
                    out.merge(a.name().substring(a.name().lastIndexOf('.') + 1), 1, Integer::sum);
                }
            }
        }
        return out;
    }
}
