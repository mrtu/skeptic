package dev.joao.skeptic.app.wiring;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.poller.PollerSchedule;
import dev.joao.skeptic.app.poller.PrPoller;
import dev.joao.skeptic.app.wiring.PollerWiring.PollerProperties;
import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

/**
 * {@link PollerWiring}: no poller unless {@code skeptic.poller.enabled}, and when enabled one that polls GitHub through
 * the app's {@link GitHubCli}, here a scripted one, so no test runs gh.
 */
class PollerWiringTest {

    @Nested
    @SpringBootTest(properties = GateHandlerConfig.NO_GH)
    @ActiveProfiles("test")
    class ByDefaultTest {
        @Autowired
        ApplicationContext context;

        @Test
        void thereIsNoPoller() {
            assertThat(context.getBeansOfType(PrPoller.class)).isEmpty();
            assertThat(context.getBeansOfType(PollerSchedule.class)).isEmpty();
            PollerProperties properties = context.getBean(PollerProperties.class);
            assertThat(properties.enabled()).isFalse();
            assertThat(properties.interval()).isEqualTo(Duration.ofMinutes(10));
        }
    }

    @Nested
    @SpringBootTest(
            properties = {
                GateHandlerConfig.NO_GH,
                "skeptic.poller.enabled=true",
                "skeptic.git.github-url=https://github.com/example/netspring"
            })
    @ActiveProfiles("test")
    @Import(EnabledTest.Gh.class)
    class EnabledTest {

        static final ScriptedProcessRunner GH =
                new ScriptedProcessRunner().on(cmd("gh", "search", "prs"), ProcessResult.ok("[]"));

        /** gh, scripted: the poller's runner, and nothing else's. */
        @TestConfiguration(proxyBeanMethods = false)
        static class Gh {
            @Bean
            @Primary
            GitHubCli scriptedGitHubCli() {
                return new GitHubCli(GH);
            }
        }

        @Autowired
        PollerSchedule schedule;

        @Test
        void itPollsTheConfiguredRepositoryEveryTenMinutes() throws InterruptedException {
            assertThat(schedule.isRunning()).isTrue();
            assertThat(schedule.interval()).isEqualTo(Duration.ofMinutes(10));
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (GH.calls().isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            List<String> search =
                    GH.calls().stream().findFirst().map(ProcessSpec::command).orElseThrow();
            assertThat(search).containsSubsequence("gh", "search", "prs", "--review-requested=@me", "--state=open");
            assertThat(search).containsSubsequence("--repo", "example/netspring");
        }
    }

    @Test
    void anIntervalUnderAMinuteIsRefused() {
        assertThatThrownBy(() -> new PollerProperties(true, Duration.ofSeconds(59)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("skeptic.poller.interval");
    }
}
