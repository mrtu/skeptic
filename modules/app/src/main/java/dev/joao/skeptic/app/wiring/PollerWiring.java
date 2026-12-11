package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.poller.PollerSchedule;
import dev.joao.skeptic.app.poller.PrPoller;
import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Clock;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * The PR poller (DESIGN §5.4), off unless {@code skeptic.poller.enabled} is true. Every {@code skeptic.poller.interval}
 * (10 minutes) by the {@link Clock} it lists the open PRs of {@code skeptic.git.github-url}'s repository whose review
 * is requested from the user, and enqueues a {@code SYNC} at poller priority for each PR whose head moved. gh runs
 * through {@link GitHubCli}'s read-only allow list. It never starts a review.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PollerWiring.PollerProperties.class)
public class PollerWiring {

    static final String PREFIX = "skeptic.poller";

    /**
     * {@code skeptic.poller.*}.
     *
     * @param enabled poll GitHub. Off by default: Skeptic reads GitHub only when the user asks, or turned this on
     * @param interval between two polls, by the clock
     */
    @ConfigurationProperties(PREFIX)
    public record PollerProperties(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("10m") Duration interval) {
        public PollerProperties {
            if (interval.compareTo(Duration.ofMinutes(1)) < 0) {
                throw new IllegalArgumentException(PREFIX + ".interval must be at least a minute: " + interval);
            }
        }
    }

    /** True when {@code skeptic.poller.enabled} binds to true. */
    static final class PollerOn implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Boolean.TRUE.equals(Binder.get(context.getEnvironment())
                    .bind(PREFIX + ".enabled", Boolean.class)
                    .orElse(Boolean.FALSE));
        }
    }

    /** The poller and its schedule, only when enabled. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(PollerOn.class)
    static class On {

        @Bean
        PrPoller prPoller(
                GitHubCli gitHubCli,
                PrSnapshots prSnapshots,
                ObjectProvider<JobQueue> queue,
                SkepticProperties skeptic) {
            String url = skeptic.git().url();
            String repo = PrPoller.Settings.repoOf(url)
                    .orElseThrow(() -> new IllegalArgumentException(PREFIX
                            + ".enabled needs skeptic.git.github-url to be https://github.com/<owner>/<name>: " + url));
            return new PrPoller(
                    gitHubCli, prSnapshots, queue::getObject, new PrPoller.Settings(repo, skeptic.dataDir()));
        }

        @Bean
        PollerSchedule pollerSchedule(
                PrPoller poller, Clock clock, PollerProperties properties, ObjectProvider<Downtime> downtime) {
            return new PollerSchedule(poller, clock, properties.interval(), downtime.getIfAvailable(Downtime::none));
        }
    }
}
