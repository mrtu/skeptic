package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.code.IndexStatus;
import java.util.Optional;

/** Whether the index can give the symbols of one side of the diff, and why not. */
public enum IndexAvailability {
    /** Indexed and ready. */
    READY,
    /** The index has no entry for the commit. */
    NOT_INDEXED,
    /** The commit is being indexed. */
    INDEXING,
    /** Indexing the commit failed. */
    FAILED;

    /** The availability an index status gives, {@link #NOT_INDEXED} for none. */
    public static IndexAvailability of(Optional<IndexStatus> status) {
        return status.map(s -> switch (s.state()) {
                    case READY -> READY;
                    case INDEXING -> INDEXING;
                    case FAILED -> FAILED;
                })
                .orElse(NOT_INDEXED);
    }
}
