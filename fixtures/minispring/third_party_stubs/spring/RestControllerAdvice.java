package io.example.third_party.spring;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Stub for Spring's @RestControllerAdvice annotation.
 * Combines @ControllerAdvice and @ResponseBody.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RestControllerAdvice {
    String value() default "";
}
