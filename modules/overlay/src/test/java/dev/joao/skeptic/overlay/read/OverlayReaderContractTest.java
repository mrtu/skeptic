package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.testing.OverlayQueryContract;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;

/**
 * The reader over a copy of {@code fixtures/overlay} passes the contract.
 *
 * <p>OVL-3 rebuilt the fixture in the real overlay's shape (overlay format §1.7), so the contract's cases that name
 * the old fixture are switched off here until the coordinator updates {@code OverlayQueryContract}: module
 * {@code polymon-graphql} is now {@code polymon/handlers/graphql}, finding ids are {@code F-} and hex, flag notes cite
 * their own evidence, entries carry no parameters, and findings join a symbol through the index only.
 * {@link OverlayReaderFixtureTest} states the same behaviour over the new fixture.
 */
@ExtendWith(OverlayReaderContractTest.OldFixtureCases.class)
class OverlayReaderContractTest extends OverlayQueryContract {
    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    @Override
    protected OverlayQuery overlay() {
        return fixture.reader();
    }

    @Override
    protected OverlayQuery noOverlay() {
        return new OverlayReader(tempDir.resolve("no-such-checkout"), fixture.objects, fixture.facts, fixture.clock);
    }

    @Override
    protected CommitSha overlayCommit() {
        return fixture.overlay();
    }

    @Override
    protected CommitSha changedCommit() {
        return fixture.changed();
    }

    @Override
    protected CommitSha unindexedCommit() {
        return fixture.other();
    }

    /** Switches off the contract's cases that name the old fixture, which a subclass can't override. */
    static final class OldFixtureCases implements ExecutionCondition {
        private static final Set<String> CASES = Set.of(
                "aSymbolNoteSaysWhenItWasJoinedByNameOnly",
                "moduleOfTakesTheLongestScopePath",
                "forSymbolGivesContractLogicFlagsAndOpenFindings",
                "notesAreStaleWhenTheirFileChanged",
                "anEntryWrittenWithParametersGoesToThatOverloadOnly",
                "forModuleGivesOpenFindingsFlagsAndSurfaces");

        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return context.getTestMethod()
                    .map(Method::getName)
                    .filter(CASES::contains)
                    .map(name -> ConditionEvaluationResult.disabled(
                            "OVL-3: " + name + " names the old fixture, see OverlayReaderFixtureTest"))
                    .orElseGet(() -> ConditionEvaluationResult.enabled("not about the old fixture"));
        }
    }
}
