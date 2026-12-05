package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.JobHandler;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The handlers registered with the queue, by job type. {@code JobsWiring} builds it from every
 * {@link Registration} bean. The API refuses jobs of a type nobody handles, rather than letting them abort.
 */
public record JobHandlers(Map<JobType, JobHandler> byType) {

    public JobHandlers {
        byType = Map.copyOf(byType);
    }

    /** One handler for one job type, declared as a bean by the wiring class of the module that owns it. */
    public record Registration(JobType type, JobHandler handler) {}

    public static JobHandlers of(List<Registration> registrations) {
        Map<JobType, JobHandler> map = new java.util.EnumMap<>(JobType.class);
        for (Registration r : registrations) {
            if (map.put(r.type(), r.handler()) != null) {
                throw new IllegalStateException("two handlers for " + r.type());
            }
        }
        return new JobHandlers(map);
    }

    public Optional<JobHandler> handler(JobType type) {
        return Optional.ofNullable(byType.get(type));
    }

    /** The stages the handler declares, in order. Empty when there is no handler or it declares none. */
    public List<String> stages(JobType type) {
        return handler(type).map(JobHandler::stages).orElse(List.of());
    }
}
