package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.GIT;
import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.McpWiring;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryProposals;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;

/**
 * {@code McpWiring} builds the registry from whatever port beans exist, answers 503 while any is missing, and exposes
 * the {@link TokenIssuer} that WF-2 will use.
 */
class McpWiringTest {

    private static final MutableClock CLOCK = new MutableClock();

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Base.class, McpWiring.class)
            .withPropertyValues(
                    "skeptic.data-dir=/tmp/skeptic-mcp",
                    "skeptic.run-root=/tmp/skeptic-mcp/runs",
                    "skeptic.skill-dir=/tmp/skeptic-mcp/skill",
                    "skeptic.corpus-dir=/tmp/skeptic-mcp/corpus",
                    "skeptic.netspring-clone=/tmp/skeptic-mcp/netspring",
                    "skeptic.cost-cap=5",
                    "skeptic.security.content-security-policy=default-src 'self'");

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SkepticProperties.class)
    static class Base {
        @Bean
        Clock clock() {
            return CLOCK;
        }
    }

    private static ApplicationContextRunner withPorts(ApplicationContextRunner runner) {
        return runner.withBean(PrSnapshots.class, InMemoryPrSnapshots::new)
                .withBean(FactsStore.class, InMemoryFactsStore::new)
                .withBean(GitObjects.class, () -> GIT)
                .withBean(DiffSource.class, () -> GIT)
                .withBean(SubmissionSink.class, () -> new InMemoryFindings(GIT, GIT, new UlidGenerator(CLOCK)));
    }

    @Test
    void withAllPortsTheReadAndSubmitToolsAreServedWithoutOverlayTools() {
        withPorts(context).run(ctx -> {
            assertThat(toolNames(ctx))
                    .containsExactly(
                            "facts",
                            "ci_log",
                            "history",
                            "github_pr",
                            "github_threads",
                            "github_checks",
                            "linear_issue",
                            "source",
                            "grep",
                            "submit_finding",
                            "submit_disposition",
                            "submit_hint");
        });
    }

    @Test
    void aRealProposalStoreSwitchesTheOverlayToolsOn() {
        // APP-7: with the overlay configured, its proposal store is the sink and the agent may propose to it
        withPorts(context)
                .withBean(ProposalSink.class, () -> new InMemoryProposals(java.util.Set.of()))
                .run(ctx -> {
                    assertThat(toolNames(ctx))
                            .hasSize(16)
                            .contains("overlay_finding", "overlay_learn", "overlay_flow", "overlay_flag");
                });
    }

    @Test
    void withoutAProposalStoreTheOverlayToolsStayOff() {
        // No overlay configured: the rejecting stand-in is the sink and no overlay tool is offered
        withPorts(context).run(ctx -> {
            assertThat(toolNames(ctx)).hasSize(12).noneMatch(name -> name.startsWith("overlay"));
        });
    }

    @Test
    void theTokenIssuerIsABeanAndItsTokensAreTheOnesTheTransportAccepts() {
        withPorts(context).run(ctx -> {
            TokenIssuer issuer = ctx.getBean(TokenIssuer.class);
            BearerToken token = issuer.issue(SCOPE_A, Duration.ofMinutes(1));
            BearerAuthenticator authenticator = ctx.getBean(BearerAuthenticator.class);

            assertThat(authenticator
                            .authenticate(List.of("Bearer " + token.value()))
                            .scope())
                    .contains(SCOPE_A);
            issuer.revoke(token);
            assertThat(authenticator
                            .authenticate(List.of("Bearer " + token.value()))
                            .scope())
                    .isEmpty();
        });
    }

    @Test
    void withAMissingPortTheContextStartsAndToolsAre503() {
        for (String missing : List.of("snapshots", "facts", "git", "diffs", "submissions")) {
            ApplicationContextRunner runner = context;
            if (!missing.equals("snapshots")) {
                runner = runner.withBean(PrSnapshots.class, InMemoryPrSnapshots::new);
            }
            if (!missing.equals("facts")) {
                runner = runner.withBean(FactsStore.class, InMemoryFactsStore::new);
            }
            // GIT is both ports, so each is registered through a view that is only that port
            if (!missing.equals("git")) {
                runner = runner.withBean(GitObjects.class, McpWiringTest::gitOnly);
            }
            if (!missing.equals("diffs")) {
                runner = runner.withBean(DiffSource.class, () -> GIT::diff);
            }
            if (!missing.equals("submissions")) {
                runner = runner.withBean(
                        SubmissionSink.class, () -> new InMemoryFindings(GIT, GIT, new UlidGenerator(CLOCK)));
            }
            runner.run(ctx -> {
                assertThat(ctx).as(missing).hasNotFailed();
                assertThat(list(ctx).status()).as(missing).isEqualTo(503);
            });
        }
    }

    @Test
    void limitsHaveDefaultsAndCanBeSet() {
        context.run(ctx -> {
            SkepticProperties.Mcp properties =
                    ctx.getBean(SkepticProperties.class).mcp();
            assertThat(properties.maxRequestSize()).isEqualTo(DataSize.ofMegabytes(1));
            assertThat(properties.callTimeout()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.maxConcurrentCalls()).isEqualTo(8);
            assertThat(properties.maxCallsPerToken()).isEqualTo(4);
        });
        context.withPropertyValues("skeptic.mcp.max-request-size=2KB", "skeptic.mcp.call-timeout=5s")
                .run(ctx -> {
                    SkepticProperties.Mcp properties =
                            ctx.getBean(SkepticProperties.class).mcp();
                    assertThat(properties.maxRequestSize()).isEqualTo(DataSize.ofKilobytes(2));
                    assertThat(properties.callTimeout()).isEqualTo(Duration.ofSeconds(5));
                });
    }

    @Test
    void nonsenseLimitsFailTheContext() {
        context.withPropertyValues("skeptic.mcp.max-concurrent-calls=0")
                .run(ctx -> assertThat(ctx).hasFailed());
        context.withPropertyValues("skeptic.mcp.call-timeout=0s")
                .run(ctx -> assertThat(ctx).hasFailed());
        context.withPropertyValues("skeptic.mcp.max-request-size=0B")
                .run(ctx -> assertThat(ctx).hasFailed());
        context.withPropertyValues("skeptic.mcp.max-calls-per-token=9")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void theStandInProposalSinkRejectsEverything() {
        var result = new RejectingProposalSink()
                .propose(
                        SCOPE_A,
                        new dev.joao.skeptic.core.overlay.OverlayProposal(
                                Optional.of(SCOPE_A.job()),
                                dev.joao.skeptic.core.overlay.ProposalKind.FLAG,
                                "m",
                                "{}"));

        assertThat(result)
                .isEqualTo(new dev.joao.skeptic.core.overlay.ProposalResult.Rejected(
                        List.of("overlay proposals arrive in M4")));
    }

    private static GitObjects gitOnly() {
        return (GitObjects) java.lang.reflect.Proxy.newProxyInstance(
                GitObjects.class.getClassLoader(), new Class<?>[] {GitObjects.class}, (proxy, method, args) -> {
                    try {
                        return method.invoke(GIT, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static McpProtocol.Response list(AssertableApplicationContext ctx) {
        return ctx.getBean(McpProtocol.class)
                .handle(
                        SCOPE_A,
                        McpHttpTests.toolsList().getBytes(StandardCharsets.UTF_8),
                        Optional.empty(),
                        Optional.empty());
    }

    private static List<String> toolNames(AssertableApplicationContext ctx) {
        McpProtocol.Response response = list(ctx);
        assertThat(response.status()).isEqualTo(200);
        List<String> names = new ArrayList<>();
        for (JsonNode tool : response.body().orElseThrow().at("/result/tools")) {
            names.add(tool.get("name").asString());
        }
        return names;
    }
}
