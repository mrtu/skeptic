package io.example.third_party.spring;
import java.lang.annotation.*;
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Scheduled {
    long fixedRate() default -1;
    String cron() default "";
}
