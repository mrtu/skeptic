package dev.joao.skeptic.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Component scanning covers {@code dev.joao.skeptic.app} only. Other modules have no Spring annotations and are
 * wired by one {@code @Configuration} class per module in {@code app.wiring} (IMPLEMENTATION §2.3).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SkepticApplication {

    public static void main(String[] args) {
        SpringApplication.run(SkepticApplication.class, args);
    }
}
