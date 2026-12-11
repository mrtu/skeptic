package dev.joao.skeptic.analyse.signals;

/**
 * One signal of DESIGN §6.5: finds the reasons to look of one kind in a PR. Named so to avoid clashing with
 * {@link dev.joao.skeptic.core.plan.Signal}, the value it produces.
 *
 * <p>A detector never claims a bug: its messages say what to look at. It is deterministic, bounded in time and memory
 * on a large PR, and treats file contents and names as untrusted data, quoting and cutting them in its messages. When
 * it could not look at everything (a file over a size cap, an unparseable schema, a search cut at a limit), it says so
 * in {@link Detection#notes()}, so an empty result never reads as clean when it is not.
 */
public interface SignalDetector {
    /** The kebab-case kind of every signal it produces, one of {@link SignalKinds#ALL}. */
    String kind();

    /** The index sides it reads. {@link SignalRunner} skips it when one of them is not ready. */
    IndexNeed needs();

    /**
     * The signals of this kind in the PR, each built with {@link SignalContext#signal}. Called only when every side
     * {@link #needs()} names is ready.
     */
    Detection detect(SignalContext context);
}
