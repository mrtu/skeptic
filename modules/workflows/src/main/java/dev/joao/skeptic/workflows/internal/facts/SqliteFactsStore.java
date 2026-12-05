package dev.joao.skeptic.workflows.internal.facts;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * SQLite {@link FactsStore}: one row per (PR, head) in {@code facts_pack}. The facts are kept as a JSON array, each
 * fact's payload as the exact string it was given, so a pack reads back equal to the one saved.
 */
public final class SqliteFactsStore implements FactsStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<FactDto>> FACTS = new TypeReference<>() {};

    private final JdbcClient jdbc;

    public SqliteFactsStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void save(FactsPack pack) {
        jdbc.sql("""
                        INSERT INTO facts_pack (pr, head_sha, merge_base, generated_at, facts_json)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (pr, head_sha) DO UPDATE SET
                            merge_base = excluded.merge_base,
                            generated_at = excluded.generated_at,
                            facts_json = excluded.facts_json
                        """)
                .param(pack.pr().value())
                .param(pack.head().hex())
                .param(pack.mergeBase().hex())
                .param(pack.generatedAt().toString())
                .param(serialise(pack.facts()))
                .update();
    }

    @Override
    public Optional<FactsPack> latest(PrNumber pr) {
        // ISO-8601 instants from Instant.toString() sort as text only at equal precision, so order on the parsed
        // value instead
        return jdbc.sql("SELECT * FROM facts_pack WHERE pr = ?").param(pr.value()).query(this::map).list().stream()
                .max(java.util.Comparator.comparing(FactsPack::generatedAt));
    }

    @Override
    public Optional<FactsPack> at(PrNumber pr, CommitSha head) {
        return jdbc.sql("SELECT * FROM facts_pack WHERE pr = ? AND head_sha = ?")
                .param(pr.value())
                .param(head.hex())
                .query(this::map)
                .optional();
    }

    private FactsPack map(ResultSet rs, int row) throws SQLException {
        return new FactsPack(
                PrNumber.of(rs.getInt("pr")),
                CommitSha.of(rs.getString("head_sha")),
                CommitSha.of(rs.getString("merge_base")),
                Instant.parse(rs.getString("generated_at")),
                deserialise(rs.getString("facts_json")));
    }

    private static String serialise(List<Fact> facts) {
        try {
            return MAPPER.writeValueAsString(facts.stream()
                    .map(f -> new FactDto(
                            f.id(),
                            f.kind().name(),
                            f.source().name(),
                            f.commit().hex(),
                            f.title(),
                            f.payloadJson()))
                    .toList());
        } catch (JacksonException e) {
            throw new InfrastructureException("failed to serialise facts", e);
        }
    }

    private static List<Fact> deserialise(String json) {
        try {
            return MAPPER.readValue(json, FACTS).stream()
                    .map(d -> new Fact(
                            d.id(),
                            FactKind.valueOf(d.kind()),
                            FactSource.valueOf(d.source()),
                            CommitSha.of(d.commit()),
                            d.title(),
                            d.payloadJson()))
                    .toList();
        } catch (JacksonException e) {
            throw new InfrastructureException("failed to read facts", e);
        }
    }

    private record FactDto(String id, String kind, String source, String commit, String title, String payloadJson) {}
}
