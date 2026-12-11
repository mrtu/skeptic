package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static dev.joao.skeptic.findings.export.ProposalFixture.title;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.rollback.RollbackOutcome;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** "Revert to here" (finding-threads §5.1): one plan per row of the table, the plan check, a rollback of a rollback. */
class RollbackTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private ProposalFixture p;
    private Rollbacks rollbacks;
    private final DocumentedRulesLint rules = new DocumentedRulesLint();

    @BeforeEach
    void setUp() {
        f = new ExportFixture(dir);
        p = new ProposalFixture(f, ReopenProbe.accepting());
        rollbacks = FindingsModule.rollbacks(f.db.dataSource(), f.git, f.ids, f.clock, ReopenProbe.accepting());
    }

    @AfterEach
    void close() {
        f.close();
    }

    private String newest(FindingKey finding) {
        return events(finding).getFirst().id();
    }

    private List<FindingEvent> events(FindingKey finding) {
        return FindingsModule.events(f.db.dataSource(), f.ids).of(finding, Optional.empty(), 100);
    }

    private void export() {
        ExportResult result =
                p.exporter(rules, ReopenProbe.accepting()).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));
        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
    }

    private RollbackPlan plan(FindingKey finding, String to) {
        return rollbacks.plan(finding, to).orElseThrow();
    }

    private static List<EditPayload> created(RollbackPlan plan) {
        return plan.steps().stream()
                .filter(RollbackPlan.Step.Create.class::isInstance)
                .map(s -> ((RollbackPlan.Step.Create) s).payload())
                .toList();
    }

    private RollbackOutcome.Applied apply(FindingKey finding, RollbackPlan plan) {
        RollbackOutcome outcome = rollbacks.apply(finding, plan.to(), plan.planSha256(), "joao");
        assertThat(outcome).as(outcome.toString()).isInstanceOf(RollbackOutcome.Applied.class);
        return (RollbackOutcome.Applied) outcome;
    }

    @Test
    void aPendingEditMadeSinceIsUndoneNotInverted() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        PendingEdit severity = recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));

        RollbackPlan plan = plan(w1, created);

        assertThat(plan.steps()).containsExactly(new RollbackPlan.Step.Undo(severity.id(), EditKind.SEVERITY));
        assertThat(plan.approximations()).isEmpty();
        assertThat(plan.planSha256()).matches("[0-9a-f]{64}");
    }

    @Test
    void anExportedSeverityChangeIsInverted() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        export();

        assertThat(created(plan(w1, created)))
                .containsExactly(new EditPayload.SeverityChange(Severity.BLOCKER, Severity.WARNING));
    }

    @Test
    void exportedTitleAndFieldsGetATextEditWithTheOldValues() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.editText(
                w1,
                new EditPayload.Text(
                        Optional.of("Entries never expire"),
                        Optional.empty(),
                        Optional.of("Nothing evicts an entry."),
                        Optional.empty(),
                        Optional.empty()),
                "joao"));
        export();

        assertThat(created(plan(w1, created)))
                .containsExactly(new EditPayload.Text(
                        Optional.of("Cache is never invalidated"),
                        Optional.empty(),
                        Optional.of("Entries stay until the process restarts."),
                        Optional.empty(),
                        Optional.empty()));
    }

    @Test
    void aMovedAnchorGetsAnAnchorEditWithTheOldAnchorAndWhere() {
        FindingKey w1 = f.key("301-W1");
        Anchor first = p.anchor(5, 6, AnchorRole.PRIMARY);
        String firstWhere = "`src/main/java/io/example/settings/SettingsCache.java:5-6`";
        recorded(p.edits.accept(
                p.propose(w1, EditPayload.Text.reanchor(firstWhere, first)).id(), "joao", false));
        export();
        String movedOnce = newest(w1);
        recorded(p.edits.editText(
                w1,
                EditPayload.Text.reanchor(
                        "`src/main/java/io/example/settings/SettingsCache.java:9`", p.anchor(9, 9, AnchorRole.PRIMARY)),
                "joao"));
        export();

        assertThat(created(plan(w1, movedOnce)))
                .containsExactly(EditPayload.Text.reanchor(firstWhere.replace("`", ""), first));
    }

    @Test
    void aFindingClosedSinceIsReopened() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.voidFinding(w1, "Not a problem", "joao"));
        export();

        List<EditPayload> payloads = created(plan(w1, created));

        assertThat(payloads).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(EditKind.REOPEN);
            assertThat(((EditPayload.Accept) e).text().what()).isEqualTo("Entries stay until the process restarts.");
            assertThat(((EditPayload.Accept) e).reopens()).contains("Reverted to the state of event " + created);
        });
    }

    @Test
    void aReopenTheLinterRefusesIsAnApproximation() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.voidFinding(w1, "Not a problem", "joao"));
        export();
        Rollbacks refusing = FindingsModule.rollbacks(f.db.dataSource(), f.git, f.ids, f.clock, ReopenProbe.refusing());

        RollbackPlan plan = refusing.plan(w1, created).orElseThrow();

        assertThat(plan.steps()).isEmpty();
        assertThat(plan.approximations()).singleElement().asString().contains("301-W1", "new id");
    }

    @Test
    void aFindingVoidedThenAndOpenNowIsVoidedAgain() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        String voided = newest(s1);
        recorded(p.edits.accept(
                p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "Back"))
                        .id(),
                "joao",
                false));
        export();

        RollbackPlan plan = plan(s1, voided);

        assertThat(created(plan))
                .containsExactly(new EditPayload.VoidFinding(
                        "Reverted to the state of event " + voided + ", when it was voided"));
        assertThat(plan.approximations()).isEmpty();
    }

    @Test
    void aFixedFindingCanOnlyBeVoidedAndThePlanSaysSo() {
        FindingKey w2 = f.key("301-W2");
        p.write(MergeStatusTest.w2Fixed(f.fixtureText()));
        p.merge(f.fileText());
        String fixed = newest(w2);
        recorded(p.edits.accept(
                p.propose(w2, EditPayload.Accept.reopen(ExportFixture.text("x"), "Back"))
                        .id(),
                "joao",
                false));
        export();

        RollbackPlan plan = plan(w2, fixed);

        assertThat(created(plan))
                .singleElement()
                .satisfies(e -> assertThat(e.kind()).isEqualTo(EditKind.VOID));
        assertThat(plan.approximations())
                .containsExactly("it was fixed then: a human pass can only void it, so it is voided");
    }

    @Test
    void applyingCreatesPendingRollbackEditsWithOneEventThatNamesTheTarget() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        PendingEdit retitle = recorded(p.edits.editText(w1, title("Entries never expire"), "joao"));
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        export();
        recorded(p.edits.voidFinding(f.key("301-W2"), "Unrelated", "joao"));
        int before = events(w1).size();
        RollbackPlan plan = plan(w1, created);

        RollbackOutcome.Applied applied = apply(w1, plan);

        assertThat(applied.created()).extracting(PendingEdit::kind).containsExactly(EditKind.SEVERITY, EditKind.TEXT);
        assertThat(applied.created()).allSatisfy(e -> {
            assertThat(e.origin()).isEqualTo(EditOrigin.ROLLBACK);
            assertThat(e.by()).isEqualTo("joao");
        });
        assertThat(p.edits.pending(w1)).containsExactlyElementsOf(applied.created());
        assertThat(events(w1)).hasSize(before + 1);
        FindingEvent event = events(w1).getFirst();
        assertThat(applied.event()).contains(event.id());
        assertThat(event.operation()).isEqualTo(EventOperation.ROLLBACK_REQUESTED);
        assertThat(event.actor()).isEqualTo(Actor.user("joao"));
        assertThat(event.refs().rollbackOf()).contains(created);
        // Nothing is rewritten: the edit exported since stays exported
        assertThat(p.state(retitle)).isEqualTo("EXPORTED");
        // Once applied the finding is as the event left it, so the plan is empty
        assertThat(plan(w1, created).empty()).isTrue();
    }

    @Test
    void aPlanThatMovedSinceItWasShownIsRefused() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        RollbackPlan shown = plan(w1, created);
        recorded(p.edits.editText(w1, title("Concurrent"), "someone else"));

        RollbackOutcome outcome = rollbacks.apply(w1, created, shown.planSha256(), "joao");

        assertThat(outcome).isInstanceOfSatisfying(RollbackOutcome.Refused.class, r -> {
            assertThat(r.refusal()).isEqualTo(EditOutcome.Refusal.CONFLICT);
            assertThat(r.code()).contains(Rollbacks.ROLLBACK_PLAN_CHANGED);
        });
        assertThat(p.edits.pending(w1)).extracting(PendingEdit::kind).containsExactly(EditKind.SEVERITY, EditKind.TEXT);
    }

    @Test
    void aRollbackOfARollbackRestoresTheStateBetweenThem() {
        FindingKey w1 = f.key("301-W1");
        String created = newest(w1);
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        recorded(p.edits.editText(w1, title("Entries never expire"), "joao"));
        String between = newest(w1);
        apply(w1, plan(w1, created));
        assertThat(p.edits.pending(w1)).isEmpty();

        apply(w1, plan(w1, between));

        assertThat(p.edits.pending(w1))
                .extracting(PendingEdit::payload)
                .containsExactly(
                        new EditPayload.SeverityChange(Severity.WARNING, Severity.BLOCKER),
                        title("Entries never expire"));
        assertThat(plan(w1, between).empty()).isTrue();
    }

    @Test
    void anUnknownEventHasNoPlan() {
        FindingKey w1 = f.key("301-W1");
        String other = newest(f.key("301-W2"));
        assertThat(rollbacks.plan(w1, other)).isEmpty();
        assertThat(rollbacks.apply(w1, other, "0".repeat(64), "joao"))
                .isInstanceOfSatisfying(
                        RollbackOutcome.Refused.class,
                        r -> assertThat(r.refusal()).isEqualTo(EditOutcome.Refusal.NOT_FOUND));
    }
}
