package dev.joao.skeptic.app.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.findings.HumanPassGate;
import dev.joao.skeptic.app.config.SkepticProperties;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the frontend and {@code bin/skeptic} need before anything else: the version, the feature flags, and why
 * human edits are off when they are (W-1).
 */
@RestController
public class MetaController {

    private final SkepticProperties properties;
    private final HumanPassGate gate;

    public MetaController(SkepticProperties properties, HumanPassGate gate) {
        this.properties = properties;
        this.gate = gate;
    }

    /**
     * The contract's {@code Meta}.
     *
     * @param editsProbing present and true while the linter's answer is not known yet, so the UI asks again (F17-1)
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Meta(
            String name,
            String version,
            Map<String, Boolean> features,
            Optional<String> editsBlocked,
            Optional<Boolean> editsProbing) {}

    @GetMapping("/api/meta")
    public Meta meta() {
        String version = MetaController.class.getPackage().getImplementationVersion();
        HumanPassGate.State edits = gate.state();
        return new Meta(
                "skeptic",
                version == null ? "dev" : version,
                new TreeMap<>(properties.features()),
                edits.refusal(),
                edits.unknown() ? Optional.of(true) : Optional.empty());
    }
}
