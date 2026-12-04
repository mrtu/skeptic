package dev.joao.skeptic.app.config;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Application settings, bound from {@code skeptic.*}.
 *
 * @param dataDir where {@code skeptic.db}, {@code index.db}, the main clone and run directories live
 * @param runRoot where per-job run directories are created
 * @param skillDir the directory containing the code-review skill
 * @param corpusDir directory with review file corpus for testing
 * @param netspringClone path to the main netspring clone
 * @param costCap maximum spend per PR head
 * @param features feature flags (IMPLEMENTATION §5). Unfinished user-visible features merge switched off
 * @param security security settings including CSP
 */
@ConfigurationProperties("skeptic")
public record SkepticProperties(
        Path dataDir,
        Path runRoot,
        Path skillDir,
        Path corpusDir,
        Path netspringClone,
        BigDecimal costCap,
        Map<String, Boolean> features,
        Security security) {

    public SkepticProperties {
        if (dataDir == null) {
            throw new IllegalArgumentException("skeptic.data-dir is required");
        }
        if (runRoot == null) {
            throw new IllegalArgumentException("skeptic.run-root is required");
        }
        if (skillDir == null) {
            throw new IllegalArgumentException("skeptic.skill-dir is required");
        }
        if (corpusDir == null) {
            throw new IllegalArgumentException("skeptic.corpus-dir is required");
        }
        if (netspringClone == null) {
            throw new IllegalArgumentException("skeptic.netspring-clone is required");
        }
        if (costCap == null) {
            throw new IllegalArgumentException("skeptic.cost-cap is required");
        }
        if (security == null || security.contentSecurityPolicy() == null) {
            throw new IllegalArgumentException("skeptic.security.content-security-policy is required");
        }
        features = features == null ? Map.of() : Map.copyOf(features);
    }

    public record Security(String contentSecurityPolicy) {
        public Security {
            if (contentSecurityPolicy == null || contentSecurityPolicy.isBlank()) {
                throw new IllegalArgumentException("content-security-policy must not be blank");
            }
        }
    }
}
