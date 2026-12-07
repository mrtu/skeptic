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

    private static final String[] REQUIRED = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "skeptic.data-dir=/tmp/skeptic-props",
        "skeptic.run-root=/tmp/skeptic-props/runs",
        "skeptic.skill-dir=/tmp",
        "skeptic.corpus-dir=/tmp",
        "skeptic.netspring-clone=/tmp",
        "skeptic.cost-cap=1.00",
        "skeptic.security.content-security-policy=default-src 'self'"
    };

    private static ApplicationContextRunner properties(String... extra) {
        return new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnly.class)
                .withPropertyValues(REQUIRED)
                .withPropertyValues(extra);
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.context.properties.EnableConfigurationProperties(SkepticProperties.class)
    static class PropertiesOnly {}

    @Test
    void theSectionsMovedIntoSkepticPropertiesHaveTheirDefaults() {
        properties().run(context -> {
            SkepticProperties p = context.getBean(SkepticProperties.class);
            assertThat(p.git().mainClonePath()).isEqualTo(Path.of("/tmp/skeptic-props/repo"));
            assertThat(p.git().url()).isEqualTo(SkepticProperties.NETSPRING_URL);
            assertThat(p.sync().ghPath()).isNull();
            assertThat(p.mcp()).isEqualTo(SkepticProperties.Mcp.defaults());
            assertThat(p.review().model()).isNull();
            assertThat(p.review().allowedModels()).isNull();
            assertThat(p.review().preflightAtStartUpEnabled()).isFalse();
            assertThat(p.reviewsDir()).isEqualTo(Path.of("/tmp"));
            assertThat(p.vertex().project()).isNull();
        });
    }

    @Test
    void theSectionsBindFromTheirPrefixes() {
        properties(
                        "skeptic.git.main-clone=/srv/clone",
                        "skeptic.git.github-url=https://github.com/example/repo",
                        "skeptic.sync.gh-path=/opt/bin/gh",
                        "skeptic.mcp.call-timeout=5s",
                        "skeptic.mcp.max-calls-per-token=2",
                        "skeptic.review.effort=xhigh",
                        "skeptic.review.type-budget-usd=12.5",
                        "skeptic.review.mcp-url=http://127.0.0.1:7779/mcp",
                        "skeptic.review.allowed-models=claude-a,claude-b",
                        "skeptic.review.preflight-at-start-up=true",
                        "skeptic.review.reviews-dir=/srv/reviews/../pr-analysis",
                        "skeptic.vertex.project=my-project-1",
                        "skeptic.vertex.region=us-east5")
                .run(context -> {
                    SkepticProperties p = context.getBean(SkepticProperties.class);
                    assertThat(p.git().mainClonePath()).isEqualTo(Path.of("/srv/clone"));
                    assertThat(p.git().url()).isEqualTo("https://github.com/example/repo");
                    assertThat(p.sync().ghPath()).isEqualTo("/opt/bin/gh");
                    assertThat(p.mcp().callTimeout()).hasSeconds(5);
                    assertThat(p.mcp().maxCallsPerToken()).isEqualTo(2);
                    assertThat(p.review().effort()).isEqualTo("xhigh");
                    assertThat(p.review().typeBudgetUsd()).isEqualByComparingTo("12.5");
                    // FIX-6's ReviewExtras keys, now in SkepticProperties.Review
                    assertThat(p.review().allowedModels()).containsExactly("claude-a", "claude-b");
                    assertThat(p.review().preflightAtStartUpEnabled()).isTrue();
                    assertThat(p.reviewsDir()).isEqualTo(Path.of("/srv/pr-analysis"));
                    assertThat(p.vertex().project()).isEqualTo("my-project-1");
                    assertThat(p.vertex().region()).isEqualTo("us-east5");
                });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            value = {
                "skeptic.cost-cap=0|skeptic.cost-cap must be positive",
                "skeptic.git.github-url=http://github.com/x|skeptic.git.github-url must be an https URL",
                "skeptic.mcp.max-calls-per-token=9|skeptic.mcp.max-calls-per-token must be between",
                "skeptic.mcp.call-timeout=0s|skeptic.mcp.call-timeout must be positive",
                "skeptic.review.effort=extreme|skeptic.review.effort must be",
                "skeptic.review.type-budget-usd=-1|skeptic.review.type-budget-usd must be positive",
                "skeptic.review.max-duration=0s|skeptic.review.max-duration must be positive",
                "skeptic.review.mcp-url=http://evil.example/mcp|skeptic.review.mcp-url must be an http URL",
                "skeptic.review.allowed-models=a, ,b|skeptic.review.allowed-models must not be blank",
                "skeptic.vertex.project=Bad Project|skeptic.vertex.project is not",
                "skeptic.vertex.region=mars|skeptic.vertex.region is not"
            })
    void aBadValueStopsTheStartWithTheProperty(String property, String message) {
        properties(property).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageStartingWith(message);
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
