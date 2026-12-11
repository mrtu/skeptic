package dev.joao.skeptic.app.api.overlay;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The overlay endpoints' errors (the contract's {@code OverlayProblem}): RFC 9457 problems with a {@code code}, the
 * proposal as it stands after a refused change, and the existing content a refused flow duplicates.
 */
@RestControllerAdvice(basePackageClasses = OverlayProblems.class)
public class OverlayProblems extends ApiProblems {

    /** No overlay is configured (503), the detail says why. */
    public static final String OVERLAY_OFF = "OVERLAY_OFF";

    /** Approve refused: the validation just run is not {@code ok} (409). */
    public static final String PROPOSAL_NOT_OK = "PROPOSAL_NOT_OK";

    /** The proposal's status does not allow the change (409). */
    public static final String PROPOSAL_DECIDED = "PROPOSAL_DECIDED";

    /** The proposal changed between its read and the write (409). */
    public static final String PROPOSAL_CHANGED = "PROPOSAL_CHANGED";

    /** Replace refused: nothing to replace, or the conflicts changed (409). */
    public static final String REPLACE_REFUSED = "REPLACE_REFUSED";

    /** A user-drawn flow duplicates one of the module's, and replace was not chosen (409). */
    public static final String FLOW_EXISTS = "FLOW_EXISTS";

    /** A user-drawn flow breaks a rule (400), {@code errors} says which. */
    public static final String PROPOSAL_INVALID = "PROPOSAL_INVALID";

    /** The PR a flow was drawn in was never synced (404). */
    public static final String PR_NOT_SYNCED = "PR_NOT_SYNCED";

    static ErrorResponseException overlayOff(String reason) {
        return coded(HttpStatus.SERVICE_UNAVAILABLE, OVERLAY_OFF, "The overlay is off: " + reason);
    }

    static ErrorResponseException refused(String code, String detail, StoredProposal proposal, List<String> errors) {
        ErrorResponseException e = coded(HttpStatus.CONFLICT, code, detail);
        e.getBody().setProperty("proposal", ProposalJson.of(proposal));
        if (!errors.isEmpty()) {
            e.getBody().setProperty("errors", errors);
        }
        return e;
    }

    static ErrorResponseException flowExists(List<Conflict> conflicts) {
        ErrorResponseException e = coded(
                HttpStatus.CONFLICT,
                FLOW_EXISTS,
                "The module already has this flow. Look at both, then send it again with replace: true to replace it");
        e.getBody()
                .setProperty(
                        "errors",
                        conflicts.stream()
                                .map(c -> "duplicates the existing " + c.what())
                                .toList());
        e.getBody().setProperty("conflicts", ProposalJson.conflicts(conflicts));
        return e;
    }

    static ErrorResponseException invalid(String detail, List<String> errors) {
        ErrorResponseException e = coded(HttpStatus.BAD_REQUEST, PROPOSAL_INVALID, detail);
        e.getBody().setProperty("errors", errors);
        return e;
    }

    static ErrorResponseException prNotSynced(int pr) {
        return coded(HttpStatus.NOT_FOUND, PR_NOT_SYNCED, "PR " + pr + " is not synced");
    }

    private static ErrorResponseException coded(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty(CODE, code);
        return new ErrorResponseException(status, problem, null);
    }
}
