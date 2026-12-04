package dev.joao.skeptic.app.api;

import dev.joao.skeptic.app.config.SkepticProperties;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the frontend and {@code bin/skeptic} need before anything else: the version and the feature flags. */
@RestController
public class MetaController {

    private final SkepticProperties properties;

    public MetaController(SkepticProperties properties) {
        this.properties = properties;
    }

    public record Meta(String name, String version, Map<String, Boolean> features) {}

    @GetMapping("/api/meta")
    public Meta meta() {
        String version = MetaController.class.getPackage().getImplementationVersion();
        return new Meta("skeptic", version == null ? "dev" : version, new TreeMap<>(properties.features()));
    }
}
