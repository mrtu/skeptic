package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An export lapses the agent's proposals its own closes and reopens make moot, by the rule a merge follows (THR review
 * T2-6): the user's void leaves no proposal of the finding waiting, and a reopen leaves no other reopen.
 */
class ExportLapsesMootTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private ProposalFixture p;

    @BeforeEach
    void setUp() {
        f = new ExportFixture(dir);
        p = new ProposalFixture(f, ReopenProbe.accepting());
    }

    @AfterEach
    void close() {
        f.close();
    }

    @Test
    void theUsersExportedVoidLapsesTheFindingsOtherProposals() {
        FindingKey s1 = f.key("301-S1");
        PendingEdit severity = p.propose(s1, new EditPayload.SeverityChange(Severity.SUGGESTION, Severity.NIT));
        PendingEdit other = p.propose(f.key("301-W1"), ProposalFixture.title("Cache is never invalidated"));

        p.voidS1();

        assertThat(p.state(severity)).isEqualTo("REPLACED");
        assertThat(p.column(severity, "closed_reason"))
                .isEqualTo("your export closed the finding (Voided), so this proposal lapsed");
        assertThat(p.state(other)).isEqualTo("PROPOSED");
    }

    @Test
    void anExportedReopenLapsesAnotherReopenOfTheFinding() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        PendingEdit accepted = p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "Still collides"));
        PendingEdit second = p.propose(
                dev.joao.skeptic.core.job.JobId.of(f.ids.next()),
                s1,
                EditPayload.Accept.reopen(ExportFixture.text("x"), "Collides again"));
        recorded(p.edits.accept(accepted.id(), "joao", false));

        ExportResult result = p.exporter(new DocumentedRulesLint(), ReopenProbe.accepting())
                .export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
        assertThat(p.state(second)).isEqualTo("REPLACED");
        assertThat(p.column(second, "closed_reason"))
                .isEqualTo("your export reopened the finding, so this reopen lapsed");
    }
}
