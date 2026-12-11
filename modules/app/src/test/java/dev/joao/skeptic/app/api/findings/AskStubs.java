package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Stand-ins for the thread API tests: an {@code ASK} handler that holds every reply open until the test releases it
 * (no {@code claude}, no money), a pre-flight gate and a reopen probe the test sets.
 */
@TestConfiguration(proxyBeanMethods = false)
public class AskStubs {

    /** Holds each ask until released or cancelled, then succeeds without a reply. */
    public static final class HeldAsk implements JobHandler {
        private volatile boolean open;

        @Override
        public void handle(JobId job, String params, JobContext context) throws Exception {
            while (!open) {
                if (context.isCancelled()) {
                    return;
                }
                Thread.sleep(10);
            }
        }

        @Override
        public boolean isDeterministic() {
            return false;
        }

        @Override
        public List<String> stages() {
            return List.of("prepare", "run", "seal");
        }

        /** Lets every ask end, held or to come, until {@link #hold}. */
        public void releaseAll() {
            open = true;
        }

        /** Holds every ask from now on. */
        public void hold() {
            open = false;
        }
    }

    /** A pre-flight gate the test opens and closes: open unless a refusal is set. */
    public static final class SettableGate implements AskGate {
        public final AtomicReference<Optional<String>> refusal = new AtomicReference<>(Optional.empty());

        @Override
        public Optional<String> refusal() {
            return refusal.get();
        }
    }

    /** A reopen probe the test sets: accepting unless told otherwise. */
    public static final class SettableReopen implements ReopenProbe {
        public volatile boolean accepts = true;

        @Override
        public LinterProbe.HumanPass sameId() {
            return accepts
                    ? ReopenProbe.accepting().sameId()
                    : ReopenProbe.refusing().sameId();
        }
    }

    @Bean
    HeldAsk heldAsk() {
        return new HeldAsk();
    }

    @Bean
    JobHandlers.Registration heldAskRegistration(HeldAsk handler) {
        return new JobHandlers.Registration(JobType.ASK, handler);
    }

    @Bean
    @Primary
    SettableGate settableAskGate() {
        return new SettableGate();
    }

    @Bean
    @Primary
    SettableReopen settableReopen() {
        return new SettableReopen();
    }
}
