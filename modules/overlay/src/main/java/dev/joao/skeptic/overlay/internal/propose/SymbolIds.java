package dev.joao.skeptic.overlay.internal.propose;

import java.util.regex.Pattern;

/** The symbol id form the graph export writes (DESIGN §9.3, GRF-3's {@code ExportIds.ID}), without its unresolved form. */
final class SymbolIds {
    private static final Pattern ID = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*(?:#[^\\s#]+)?");

    private SymbolIds() {}

    static boolean wellFormed(String text) {
        return ID.matcher(text).matches();
    }
}
