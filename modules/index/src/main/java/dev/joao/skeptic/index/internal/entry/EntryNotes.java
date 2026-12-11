package dev.joao.skeptic.index.internal.entry;

import java.util.ArrayList;
import java.util.List;

/**
 * What entry point extraction could not record, such as a {@code dataFetcher} with a computed field name, for the
 * run's report. Keeps the first {@value #MAX_NOTES} word for word and counts the rest. Called on the binding thread
 * only, and drained by the indexer before and after each run.
 */
public final class EntryNotes {

    static final int MAX_NOTES = 20;

    private final List<String> notes = new ArrayList<>();
    private int more;

    void add(String note) {
        if (notes.size() < MAX_NOTES) {
            notes.add(note);
        } else {
            more++;
        }
    }

    /** The notes so far, with a count of those not kept, and starts afresh. */
    public List<String> drain() {
        List<String> all = new ArrayList<>(notes);
        if (more > 0) {
            all.add("And " + more + " more entry point notes.");
        }
        notes.clear();
        more = 0;
        return all;
    }

    /** A visitor that writes notes. */
    public interface Noting {
        EntryNotes notes();
    }
}
