package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Lexed head text of a changed file: the whole file, or when it can't be read, each run of added lines alone. */
final class Chunks {
    /**
     * A lexed piece of a file.
     *
     * @param firstLine the head line of the chunk's first line
     */
    record Chunk(JavaText text, int firstLine) {
        /** The head line of a 1-based line of the chunk. */
        int headLine(int chunkLine) {
            return firstLine + chunkLine - 1;
        }
    }

    private Chunks() {}

    /**
     * The head file lexed whole, or when it is not read (over a cap, missing), each run of consecutive added lines
     * lexed alone, with a note: a comment or literal opened before the run is then not seen.
     */
    static List<Chunk> of(Sources sources, Notes notes, CommitSha head, RepoPath path, HeadLines lines) {
        Optional<String> text = sources.read(head, path);
        if (text.isPresent()) {
            return List.of(new Chunk(JavaText.of(text.get()), 1));
        }
        if (lines.added().isEmpty()) {
            return List.of();
        }
        notes.add("lexed the added lines alone: " + Quote.of(path.value()));
        List<Chunk> out = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        int first = -1;
        int previous = -2;
        for (Map.Entry<Integer, String> e : lines.added().entrySet()) {
            if (e.getKey() != previous + 1 && first > 0) {
                out.add(new Chunk(JavaText.of(run.toString()), first));
                run.setLength(0);
                first = -1;
            }
            if (first < 0) {
                first = e.getKey();
            } else {
                run.append('\n');
            }
            run.append(e.getValue());
            previous = e.getKey();
        }
        out.add(new Chunk(JavaText.of(run.toString()), first));
        return out;
    }
}
