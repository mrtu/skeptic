package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.runner.PreflightGate;
import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Refuses AI runs until the latest pre-flight result for the installed CLI version and the current
 * settings template has passed (DESIGN §7.4, §14.2). The CLI version is read on every check, so an upgrade
 * closes the gate at once.
 */
public final class PreflightLedgerGate implements PreflightGate {
    private final PreflightLedger ledger;
    private final Supplier<Optional<String>> cliVersion;
    private final String templateHash;

    public PreflightLedgerGate(PreflightLedger ledger, Supplier<Optional<String>> cliVersion, String templateHash) {
        this.ledger = ledger;
        this.cliVersion = cliVersion;
        this.templateHash = templateHash;
    }

    @Override
    public Optional<String> refusal() {
        Optional<String> version = cliVersion.get();
        if (version.isEmpty()) {
            return Optional.of("cannot read the claude version, so the pre-flight canary can't be checked");
        }
        Optional<PreflightResult> latest;
        try {
            latest = ledger.latest(version.get(), templateHash);
        } catch (IOException e) {
            return Optional.of("cannot read the pre-flight ledger: " + e.getMessage());
        }
        String key = "claude " + version.get() + " and settings template " + templateHash.substring(0, 12);
        if (latest.isEmpty()) {
            return Optional.of("the pre-flight canary has not run for " + key);
        }
        if (!latest.get().passed()) {
            return Optional.of("the pre-flight canary failed for " + key + ": "
                    + latest.get().failures().stream()
                            .map(PreflightResult.Check::name)
                            .toList());
        }
        return Optional.empty();
    }
}
