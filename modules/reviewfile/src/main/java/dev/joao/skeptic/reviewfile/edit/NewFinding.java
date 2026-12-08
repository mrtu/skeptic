package dev.joao.skeptic.reviewfile.edit;

import dev.joao.skeptic.core.model.Severity;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A finding to insert. The editor assigns its id and writes it with {@code Status: Open}. Every text is
 * one line of Markdown, written as given.
 *
 * @param severity the severity, which also gives the id letter and the section
 * @param title the heading title
 * @param where the {@code Where} field, for example {@code `src/Foo.java:12-20`}
 * @param raised the date the finding is raised
 * @param what the {@code What} field
 * @param failure the {@code Failure} field, required outside Nitpicks (R012)
 * @param rule the {@code Rule} field
 */
public record NewFinding(
        Severity severity,
        String title,
        String where,
        LocalDate raised,
        String what,
        Optional<String> failure,
        String rule) {}
