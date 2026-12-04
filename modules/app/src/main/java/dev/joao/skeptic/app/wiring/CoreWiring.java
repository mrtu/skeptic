package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.core.id.UlidGenerator;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides core infrastructure beans used across all modules: system {@link Clock} for time and
 * {@link UlidGenerator} for unique identifiers (IMPLEMENTATION §2.3, §8.3).
 */
@Configuration(proxyBeanMethods = false)
public class CoreWiring {

    @Bean
    Clock systemClock() {
        return Clock.systemUTC();
    }

    @Bean
    UlidGenerator ulidGenerator(Clock clock) {
        return new UlidGenerator(clock);
    }
}
