package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.app.api.preflight.PreflightService;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.ReviewWiring.ClaudeSetup;
import dev.joao.skeptic.app.wiring.ReviewWiring.ReviewExtras;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The pre-flight canary from the app (DESIGN §7.4, FIX-6 C3). {@link PreflightService} runs it on request
 * ({@code POST /api/preflight}, {@code bin/skeptic preflight}), and with {@code skeptic.review.preflight-at-start-up}
 * it runs once at start-up, in the background, when the installed CLI version and settings template have no passing
 * result: after an install, a CLI upgrade or a change to the settings template.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class PreflightWiring {

    @Bean
    PreflightService preflightService(
            ClaudeSetup setup, SkepticProperties skeptic, ProcessRunner processes, Clock clock, UlidGenerator ids) {
        return new PreflightService(
                setup.claude()
                        .map(c -> new PreflightService.Claude(
                                c.settings(), c.options(), c.ledger(), c.gate(), c.runDirectories())),
                setup.unavailable(),
                skeptic.runRoot().toAbsolutePath().normalize(),
                skeptic.skillDir(),
                processes,
                clock,
                ids);
    }

    @Bean
    PreflightAtStartUp preflightAtStartUp(ReviewExtras review, PreflightService service) {
        return new PreflightAtStartUp(Boolean.TRUE.equals(review.preflightAtStartUp()), service);
    }

    /** Starts the canary once the context is up, if it is switched on and the gate is closed. */
    static final class PreflightAtStartUp implements SmartLifecycle {
        private final boolean enabled;
        private final PreflightService service;
        private volatile boolean running;
        private volatile @Nullable Thread thread;

        PreflightAtStartUp(boolean enabled, PreflightService service) {
            this.enabled = enabled;
            this.service = service;
        }

        @Override
        public void start() {
            running = true;
            if (!enabled) {
                return;
            }
            Optional<String> refusal = service.refusal();
            if (refusal.isEmpty()) {
                return;
            }
            log.info("Running the pre-flight canary at start-up: {}", refusal.get());
            thread = Thread.ofVirtual().name("preflight-at-start-up").start(this::runCanary);
        }

        /** The started canary's thread, for tests. Empty when none was started. */
        Optional<Thread> thread() {
            return Optional.ofNullable(thread);
        }

        private void runCanary() {
            try {
                switch (service.run()) {
                    case PreflightService.Outcome.Ran ran -> log(ran.result());
                    case PreflightService.Outcome.Busy busy -> log.info("A pre-flight canary is already running");
                    case PreflightService.Outcome.Unavailable unavailable ->
                        log.warn("The pre-flight canary can't run: {}", unavailable.reason());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                log.warn("The pre-flight canary failed to run", e);
            }
        }

        private static void log(PreflightResult result) {
            if (result.passed()) {
                log.info("Pre-flight canary passed for claude {}: REVIEW jobs can run", result.cliVersion());
            } else {
                log.warn(
                        "Pre-flight canary failed for claude {}: {}. REVIEW jobs stay refused, run bin/skeptic"
                                + " preflight after fixing it",
                        result.cliVersion(),
                        result.failures().stream()
                                .map(PreflightResult.Check::name)
                                .toList());
            }
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
