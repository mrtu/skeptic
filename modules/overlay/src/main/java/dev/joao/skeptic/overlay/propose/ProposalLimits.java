package dev.joao.skeptic.overlay.propose;

/**
 * Bounds on proposals (DESIGN §8.2, §10, §14). Text is counted in characters after trimming.
 *
 * @param findingsPerJob overlay findings one job may queue
 * @param summary a finding's summary
 * @param evidence evidence items of one finding
 * @param evidenceNote one evidence item's note
 * @param question a learn or flow question
 * @param learnFiles files of one learn proposal
 * @param flowName a flow's name
 * @param flowDescription a flow's description
 * @param flowNote one flow step's note
 * @param flowSteps steps of one flow
 * @param flagNote a flag's note
 * @param identifier a module, a path or a symbol id
 * @param fileBytes the largest file whose lines are compared
 * @param skipDepth how many calls a {@code skip} edge may fold
 * @param searchNodes symbols one edge check may visit
 */
public record ProposalLimits(
        int findingsPerJob,
        int summary,
        int evidence,
        int evidenceNote,
        int question,
        int learnFiles,
        int flowName,
        int flowDescription,
        int flowNote,
        int flowSteps,
        int flagNote,
        int identifier,
        long fileBytes,
        int skipDepth,
        int searchNodes) {
    /** DESIGN §10's caps and the MCP tools' bounds. */
    public static final ProposalLimits DEFAULT =
            new ProposalLimits(10, 300, 10, 500, 500, 10, 200, 300, 200, 30, 2_000, 1_000, 4L << 20, 8, 5_000);
}
