package dev.joao.skeptic.analyse.plan;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Golden files under {@code src/test/resources/plan}. Set the environment variable {@code UPDATE_GOLDENS=true} to
 * write them again. A missing golden fails, so a fresh checkout never passes by writing its own.
 */
final class Goldens {
    static final boolean UPDATE = "true".equals(System.getenv("UPDATE_GOLDENS"));
    static final Path DIR = Path.of("src/test/resources/plan");
    static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .changeDefaultPropertyInclusion(
                    i -> JsonInclude.Value.construct(JsonInclude.Include.NON_ABSENT, JsonInclude.Include.NON_ABSENT))
            .addMixIn(SymbolId.class, Value.class)
            .addMixIn(RepoPath.class, Value.class)
            .addMixIn(PrNumber.class, Value.class)
            .addMixIn(CommitSha.class, Hex.class)
            .build();

    /** Writes a value type as its string, as the contract does. */
    abstract static class Value {
        @JsonValue
        abstract Object value();
    }

    abstract static class Hex {
        @JsonValue
        abstract String hex();
    }

    private Goldens() {}

    static void check(String name, String actual) throws IOException {
        Path path = DIR.resolve(name);
        if (UPDATE) {
            Files.createDirectories(DIR);
            Files.writeString(path, actual);
        }
        assertThat(path).exists();
        assertThat(actual).isEqualTo(Files.readString(path));
    }

    /** The plan as JSON, each unit's bundle as an object rather than a string. */
    static String json(Plan plan) {
        ObjectNode root = MAPPER.valueToTree(plan);
        ArrayNode units = (ArrayNode) root.get("units");
        for (int i = 0; i < units.size(); i++) {
            ObjectNode unit = (ObjectNode) units.get(i);
            JsonNode bundle = MAPPER.readTree(plan.units().get(i).bundleJson());
            unit.remove("bundleJson");
            unit.set("bundle", bundle);
        }
        return MAPPER.writeValueAsString(root) + "\n";
    }

    /** The units in risk order, one line each, with every term of the formula. */
    static String risk(PlanReport report) {
        StringBuilder out = new StringBuilder();
        for (PlannedUnit u : report.units()) {
            ReviewUnit unit = u.unit();
            RiskBreakdown r = u.risk();
            out.append(String.format(
                    Locale.ROOT,
                    "%-4s %7.4f  %-12s layer %.1f + callers %.4f + entry points %.0f + signals %.2f + no test %.1f"
                            + " - test or docs %.1f  %s%n",
                    unit.id(),
                    unit.risk(),
                    u.layer().name(),
                    r.layer(),
                    r.callers(),
                    r.entryPoints(),
                    r.signals(),
                    r.noTest(),
                    r.testOrDocsOnly(),
                    unit.title()));
        }
        return out.toString();
    }

    /** The stories as indented trees, for people to read. */
    static String stories(Plan plan) {
        StringBuilder out = new StringBuilder();
        for (Story s : plan.stories()) {
            out.append(s.id())
                    .append(" ")
                    .append(s.kind())
                    .append(" \"")
                    .append(s.title())
                    .append("\" risk ")
                    .append(s.risk())
                    .append(" source ")
                    .append(s.source())
                    .append(s.traced() ? "" : " not traced")
                    .append("\n    steps ")
                    .append(s.steps())
                    .append("\n    units ")
                    .append(s.units())
                    .append("\n");
            if (!s.files().isEmpty()) {
                out.append("    files ").append(s.files()).append("\n");
            }
            for (String note : s.notes()) {
                out.append("    note ").append(note).append("\n");
            }
            for (StoryNode n : s.tree()) {
                out.append("    ").append("  ".repeat(depth(s, n))).append(n.kind());
                n.edge().ifPresent(e -> out.append(" <-").append(e));
                n.via().ifPresent(v -> out.append(" via ").append(v.simpleName()));
                out.append(" ").append(n.label());
                if (n.changed()) {
                    out.append(" *").append(n.changeKinds());
                }
                n.unit().ifPresent(u -> out.append(" ").append(u));
                if (!n.folded().isEmpty()) {
                    out.append(" ").append(n.folded());
                }
                n.wraps().ifPresent(w -> out.append(" wraps ").append(w));
                out.append("\n");
            }
        }
        return out.toString();
    }

    static int depth(Story s, StoryNode n) {
        int d = 0;
        StoryNode at = n;
        while (at.parent().isPresent()) {
            at = s.tree().get(at.parent().getAsInt());
            d++;
        }
        return d;
    }
}
