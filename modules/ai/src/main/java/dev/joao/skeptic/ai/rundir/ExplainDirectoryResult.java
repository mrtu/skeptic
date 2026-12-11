package dev.joao.skeptic.ai.rundir;

import java.util.List;

/** Result of building an explanation's run directory (AI-9). */
public sealed interface ExplainDirectoryResult permits ExplainDirectoryResult.Valid, ExplainDirectoryResult.Invalid {
    /** Built: settings valid against the schema, every file written. */
    record Valid(ExplainDirectory directory) implements ExplainDirectoryResult {}

    /** Invalid settings or a build failure. Never launch an explanation with it. */
    record Invalid(List<String> reasons) implements ExplainDirectoryResult {
        public Invalid {
            reasons = List.copyOf(reasons);
        }
    }
}
