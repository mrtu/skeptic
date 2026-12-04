package dev.joao.skeptic.store;

import java.util.regex.Pattern;

/**
 * The tables one module owns (IMPLEMENTATION §2.4). Migrations live in {@code classpath:db/<module>/} and their
 * history in a table of the module's own, {@code flyway_<module>}, so two modules adding migrations at the same
 * time can never collide on a version number.
 *
 * @param module lower-case module name, such as {@code jobs}
 * @param order modules migrate in ascending order. Dependencies first
 */
public record ModuleSchema(String module, int order) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*");

    public ModuleSchema {
        if (!NAME.matcher(module).matches()) {
            throw new IllegalArgumentException("Module name must be lower-case letters and digits: " + module);
        }
    }

    public String location() {
        return "classpath:db/" + module;
    }

    public String historyTable() {
        return "flyway_" + module;
    }
}
