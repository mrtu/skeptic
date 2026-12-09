package dev.joao.skeptic.core.code;

/**
 * The index could not be read in time: every read connection stayed busy with other queries for longer than a read
 * may wait. Says nothing about the commit, so a caller answers "try again", never "not indexed" or "nothing found".
 * The REST API maps it to a 503 and the MCP tools to {@code index_busy}.
 */
public final class IndexBusyException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public IndexBusyException(String message, Throwable cause) {
        super(message, cause);
    }
}
