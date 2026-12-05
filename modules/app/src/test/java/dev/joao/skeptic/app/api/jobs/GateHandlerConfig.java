package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.JobEventStream;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Registers {@link GateHandler} for SYNC in place of the real sync handler, which the tests switch off by pointing
 * {@code skeptic.sync.gh-path} at a file that doesn't exist.
 */
@TestConfiguration(proxyBeanMethods = false)
public class GateHandlerConfig {

    public static final String NO_GH = "skeptic.sync.gh-path=/nonexistent/skeptic-test/gh";

    @Bean
    GateHandler gateHandler(JobEventStream events) {
        return new GateHandler(events);
    }

    @Bean
    JobHandlers.Registration gateRegistration(GateHandler handler) {
        return new JobHandlers.Registration(JobType.SYNC, handler);
    }
}
