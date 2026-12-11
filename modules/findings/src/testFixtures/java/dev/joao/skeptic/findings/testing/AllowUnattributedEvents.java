package dev.joao.skeptic.findings.testing;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exempts a test class or method from {@link NoUnattributedEvents}: for a test of the unattributed path itself. Not
 * inherited by nested classes. Say why in {@link #value()}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface AllowUnattributedEvents {
    /** Why the test leaves unattributed changes. */
    String value();
}
