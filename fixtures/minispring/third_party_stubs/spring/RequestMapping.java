package io.example.third_party.spring;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface RequestMapping {
    String value() default "";

    String[] path() default {};

    RequestMethod[] method() default {};
}
