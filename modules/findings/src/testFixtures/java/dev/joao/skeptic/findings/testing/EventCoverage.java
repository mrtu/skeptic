package dev.joao.skeptic.findings.testing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Which tables hold a finding's state without the history triggers (finding-threads §4.1): a table with a finding key
 * column ({@code finding_key}, a file id {@code file_id}, or the {@code finding} table's own {@code key}) needs an
 * {@code AFTER INSERT}, {@code AFTER UPDATE} and {@code AFTER DELETE} trigger that writes {@code finding_change}, or an
 * allow-list entry that says why not. So a new table cannot slip past the log.
 */
public final class EventCoverage {
    private static final List<String> OPERATIONS = List.of("INSERT", "UPDATE", "DELETE");

    private EventCoverage() {}

    /**
     * The tables of {@code dataSource} that hold a finding key and lack a history trigger, each with what it lacks.
     *
     * @param allowed table to the reason it needs no triggers
     */
    public static List<String> uncovered(DataSource dataSource, Map<String, String> allowed) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        List<String> out = new ArrayList<>();
        for (String table : keyed(jdbc)) {
            if (allowed.containsKey(table)) {
                continue;
            }
            List<String> triggers = jdbc
                    .sql("SELECT sql FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ?")
                    .param(table)
                    .query(String.class)
                    .list()
                    .stream()
                    .map(sql -> sql.toUpperCase(Locale.ROOT).replaceAll("\\s+", " "))
                    .filter(sql -> sql.contains("FINDING_CHANGE"))
                    .toList();
            List<String> missing = OPERATIONS.stream()
                    .filter(op -> triggers.stream().noneMatch(sql -> sql.contains("AFTER " + op + " ON")))
                    .toList();
            if (!missing.isEmpty()) {
                out.add(table + " has no history trigger after " + String.join(", ", missing));
            }
        }
        return out;
    }

    /** Every table with a finding key column. */
    public static List<String> keyed(JdbcClient jdbc) {
        List<String> tables = jdbc.sql(
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
                .query(String.class)
                .list();
        List<String> out = new ArrayList<>();
        for (String table : tables) {
            List<String> columns = jdbc.sql("SELECT name FROM pragma_table_info(?)")
                    .param(table)
                    .query(String.class)
                    .list();
            if (table.equals("finding") || columns.contains("finding_key") || columns.contains("file_id")) {
                out.add(table);
            }
        }
        return out;
    }
}
