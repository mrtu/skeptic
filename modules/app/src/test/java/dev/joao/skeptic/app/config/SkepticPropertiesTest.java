package dev.joao.skeptic.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.SkepticApplication;
import java.math.BigDecimal;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class SkepticPropertiesTest {

    @Autowired
    SkepticProperties properties;

    @Test
    void propertiesAreBound() {
        assertThat(properties).isNotNull();
        assertThat(properties.dataDir()).isNotNull();
        assertThat(properties.runRoot()).isNotNull();
        assertThat(properties.skillDir()).isNotNull();
        assertThat(properties.corpusDir()).isNotNull();
        assertThat(properties.netspringClone()).isNotNull();
        assertThat(properties.costCap()).isNotNull().isGreaterThan(BigDecimal.ZERO);
        assertThat(properties.features()).isNotNull();
        assertThat(properties.security()).isNotNull();
        assertThat(properties.security().contentSecurityPolicy()).isNotBlank();
    }

    @Test
    void pathsAreResolved() {
        // Paths should be absolute (resolved from string values)
        assertThat(properties.dataDir()).isAbsolute();
        assertThat(properties.runRoot()).isAbsolute();
        assertThat(properties.skillDir()).isAbsolute();
        assertThat(properties.corpusDir()).isAbsolute();
        assertThat(properties.netspringClone()).isAbsolute();
    }

    @Test
    void featuresDefaultToEmptyMap() {
        SkepticProperties withNullFeatures = new SkepticProperties(
                Path.of("/tmp"),
                Path.of("/tmp"),
                Path.of("/tmp"),
                Path.of("/tmp"),
                Path.of("/tmp"),
                BigDecimal.TEN,
                null,
                new SkepticProperties.Security("default-src 'self'"));

        assertThat(withNullFeatures.features()).isEmpty();
    }

    @Test
    void featuresAreCopied() {
        // The features map should be immutable (copied)
        assertThat(properties.features()).isUnmodifiable();
    }

    @Test
    void startupFailsForMissingDataDir() {
        new ApplicationContextRunner()
                .withUserConfiguration(SkepticApplication.class)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite::memory:",
                        "skeptic.run-root=/tmp",
                        "skeptic.skill-dir=/tmp",
                        "skeptic.corpus-dir=/tmp",
                        "skeptic.netspring-clone=/tmp",
                        "skeptic.cost-cap=1.00",
                        "skeptic.security.content-security-policy=default-src 'self'")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasRootCauseMessage("skeptic.data-dir is required");
                });
    }

    @Test
    void startupFailsForMissingCsp() {
        new ApplicationContextRunner()
                .withUserConfiguration(SkepticApplication.class)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite::memory:",
                        "skeptic.data-dir=/tmp",
                        "skeptic.run-root=/tmp",
                        "skeptic.skill-dir=/tmp",
                        "skeptic.corpus-dir=/tmp",
                        "skeptic.netspring-clone=/tmp",
                        "skeptic.cost-cap=1.00")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasRootCauseMessage("skeptic.security.content-security-policy is required");
                });
    }
}
