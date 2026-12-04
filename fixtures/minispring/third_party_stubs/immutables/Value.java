package io.example.third_party.immutables;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

public final class Value {
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Immutable {
    }
}
