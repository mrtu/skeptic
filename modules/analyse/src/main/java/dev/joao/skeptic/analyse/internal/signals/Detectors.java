package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalDetector;
import java.util.List;

/** Every detector of DESIGN §6.5, one per kind. */
public final class Detectors {
    private Detectors() {}

    public static List<SignalDetector> all() {
        return List.of(
                new NewEntryPointDetector(),
                new GraphqlFieldRemovedDetector(),
                new GraphqlFieldRetypedDetector(),
                new BroadCatchDetector(),
                new EmptyCatchDetector(),
                new QueryInLoopDetector(),
                new HttpInLoopDetector(),
                new OutboundCallWithoutTimeoutDetector(),
                new DaoWithoutTenantScopeDetector(),
                new NewConfigKeyDetector(),
                new NewDependencyDetector(),
                new UntestedChangeDetector(),
                new TestDeletedWithCodeDetector(),
                new TestDisabledDetector(),
                new AppliedMigrationEditedDetector(),
                new HighFanInDetector(),
                new TodoWithoutTicketDetector());
    }
}
