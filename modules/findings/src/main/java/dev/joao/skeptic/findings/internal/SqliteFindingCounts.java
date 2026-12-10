package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingCounts;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@link FindingCounts} over the {@code finding} table: one {@code GROUP BY} query. */
public final class SqliteFindingCounts implements FindingCounts {

    private final JdbcClient jdbc;

    public SqliteFindingCounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<PrNumber, Map<Severity, Integer>> byPrAndSeverity(Set<FindingStatus> statuses) {
        if (statuses.isEmpty()) {
            return Map.of();
        }
        List<String> names = new TreeSet<>(statuses.stream().map(Enum::name).toList())
                .stream().toList();
        String placeholders = String.join(", ", Collections.nCopies(names.size(), "?"));
        Map<PrNumber, Map<Severity, Integer>> counts = new HashMap<>();
        jdbc.sql("SELECT pr_number, current_severity, COUNT(*) AS n FROM finding WHERE status IN (" + placeholders
                        + ") GROUP BY pr_number, current_severity")
                .params(List.<Object>copyOf(names))
                .query(rs -> {
                    counts.computeIfAbsent(PrNumber.of(rs.getInt("pr_number")), pr -> new EnumMap<>(Severity.class))
                            .put(Severity.valueOf(rs.getString("current_severity")), rs.getInt("n"));
                });
        Map<PrNumber, Map<Severity, Integer>> out = new HashMap<>();
        counts.forEach((pr, bySeverity) -> out.put(pr, Collections.unmodifiableMap(bySeverity)));
        return Collections.unmodifiableMap(out);
    }
}
