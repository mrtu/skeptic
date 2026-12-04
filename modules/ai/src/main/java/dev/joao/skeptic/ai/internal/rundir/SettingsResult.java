package dev.joao.skeptic.ai.internal.rundir;

import java.util.List;

/** Result of settings generation and validation. */
sealed interface SettingsResult permits SettingsResult.Valid, SettingsResult.Invalid {
    record Valid() implements SettingsResult {}

    record Invalid(List<String> reasons) implements SettingsResult {}
}
