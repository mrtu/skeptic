package dev.joao.skeptic.app.config;

import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Application settings, bound from {@code skeptic.*}.
 *
 * @param dataDir where {@code skeptic.db}, {@code index.db}, the main clone and run directories live
 * @param features feature flags (IMPLEMENTATION §5). Unfinished user-visible features merge switched off
 */
@ConfigurationProperties("skeptic")
public record SkepticProperties(Path dataDir, Map<String, Boolean> features) {

    public SkepticProperties {
        features = features == null ? Map.of() : Map.copyOf(features);
    }
}
