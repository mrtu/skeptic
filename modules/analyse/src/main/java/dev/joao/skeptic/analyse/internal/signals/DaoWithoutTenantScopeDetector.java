package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * {@code dao-without-tenant-scope}: an added call, in a changed method, to a DAO method (the rules' {@code daoTypeNames}
 * and {@code daoPackages}) whose parameters include no org or app id (the rules' {@code tenantParameterNames} and
 * {@code tenantParameterTypes}), as the head's index declares the method. A DAO calling its own methods is not a
 * signal, and a target the index does not declare is not judged. One signal per method and target. Needs the head's
 * index.
 */
public final class DaoWithoutTenantScopeDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.DAO_WITHOUT_TENANT_SCOPE;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.HEAD;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        HeadFiles files = new HeadFiles(context, new Sources(context.git(), notes));
        SignalRules rules = context.rules();
        Map<SymbolId, Optional<Boolean>> scoped = new HashMap<>();
        Set<String> seen = new HashSet<>();
        int unknown = 0;
        for (SymbolFact member : new Members(context).changedCallables(notes)) {
            if (notes.full()) {
                break;
            }
            RepoPath path = member.location().path();
            Optional<HeadLines> lines = files.lines(path);
            if (lines.isEmpty()) {
                continue;
            }
            for (ReferenceFact call : files.callsIn(member)) {
                SymbolId target = call.target();
                if (!lines.get().isAdded(call.line())
                        || !rules.isDao(target)
                        || target.isType()
                        || target.typeName().equals(member.id().typeName())
                        || !seen.add(member.id() + " " + target)) {
                    continue;
                }
                Optional<Boolean> tenant = scoped.computeIfAbsent(target, t -> takesTenant(context, t));
                if (tenant.isEmpty()) {
                    unknown++;
                    continue;
                }
                if (tenant.get()) {
                    continue;
                }
                notes.add(context.signal(
                        kind(),
                        Optional.of(member.id()),
                        Optional.of(path),
                        OptionalInt.of(call.line()),
                        "DAO call " + Quote.of(target.simpleName())
                                + " takes no org or app id: check that what it reads or writes is scoped to the"
                                + " caller's tenant"));
            }
        }
        if (unknown > 0) {
            notes.add(unknown + " DAO calls to methods the head's index does not declare were not judged");
        }
        return notes.detection();
    }

    /** Whether the target takes a tenant parameter, empty when the index does not declare it as a method. */
    private static Optional<Boolean> takesTenant(SignalContext context, SymbolId target) {
        Optional<SymbolFact> fact = context.head().facts().symbol(context.head().commit(), target);
        if (fact.isEmpty() || fact.get().kind() != SymbolKind.METHOD) {
            return Optional.empty();
        }
        Optional<List<Parameters.Parameter>> parameters =
                Parameters.of(fact.get().signature(), fact.get().name());
        return parameters.map(list ->
                list.stream().anyMatch(p -> context.rules().isTenantParameter(p.type(), p.name())));
    }
}
