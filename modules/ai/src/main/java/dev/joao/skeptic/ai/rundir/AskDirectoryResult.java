package dev.joao.skeptic.ai.rundir;

import java.util.List;

/** Result of building an ask run directory. */
public sealed interface AskDirectoryResult permits AskDirectoryResult.Valid, AskDirectoryResult.Invalid {
    /** Built: settings valid against the schema, every file written. */
    record Valid(AskDirectory directory) implements AskDirectoryResult {}

    /** Invalid settings or a build failure. Never launch an ask with it. */
    record Invalid(List<String> reasons) implements AskDirectoryResult {
        public Invalid {
            reasons = List.copyOf(reasons);
        }
    }
}
