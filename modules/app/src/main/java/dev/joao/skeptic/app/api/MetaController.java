package dev.joao.skeptic.app.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.explain.ExplainProperties;
import dev.joao.skeptic.app.api.findings.HumanPassGate;
import dev.joao.skeptic.app.config.SkepticProperties;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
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
    private final ExplainProperties explain;
    private final HumanPassGate gate;

    public MetaController(SkepticProperties properties, ExplainProperties explain, HumanPassGate gate) {
        this.properties = properties;
        this.explain = explain;
        this.gate = gate;
    }

    /**
     * The contract's {@code Meta}.
     *
     * @param editsProbing present and true while the linter's answer is not known yet, so the UI asks again (F17-1)
     * @param githubUrl the repository's web address that links are built from (UX §6), from {@code
     *     skeptic.git.github-url}
     * @param reviewModels the models a REVIEW job's params may name, the default first (UX-7)
     * @param reviewEfforts the efforts a REVIEW job's params may name, the default first
     * @param reviewBudgetUsd the per-call budget of a review (DESIGN §5.6)
     * @param askModel the model of an agent's reply on a finding thread, {@code skeptic.ask.model} (THR-5)
     * @param askEffort the effort of a reply, {@code skeptic.ask.effort}
     * @param askBudgetUsd the most one reply may spend, {@code skeptic.ask.budget-usd}
     * @param explainModel the model of the explanation of a PR's flows, {@code skeptic.explain.model} (AI-9)
     * @param explainEffort the effort of an explanation, {@code skeptic.explain.effort}
     * @param explainBudgetUsd the most one explanation may spend, {@code skeptic.explain.budget-usd}
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Meta(
            String name,
            String version,
            Map<String, Boolean> features,
            Optional<String> editsBlocked,
            Optional<Boolean> editsProbing,
            Optional<String> githubUrl,
            List<String> reviewModels,
            List<String> reviewEfforts,
            BigDecimal reviewBudgetUsd,
            String askModel,
            String askEffort,
            BigDecimal askBudgetUsd,
            String explainModel,
            String explainEffort,
            BigDecimal explainBudgetUsd) {}

    @GetMapping("/api/meta")
    public Meta meta() {
        String version = MetaController.class.getPackage().getImplementationVersion();
        HumanPassGate.State edits = gate.state();
        return new Meta(
                "skeptic",
                version == null ? "dev" : version,
                new TreeMap<>(properties.features()),
                edits.refusal(),
                edits.unknown() ? Optional.of(true) : Optional.empty(),
                githubUrl(properties.git().url()),
                properties.review().models(),
                properties.review().efforts(),
                properties.review().budgetUsd(),
                properties.ask().model(properties.review()),
                properties.ask().effortOrDefault(),
                properties.ask().budgetOrDefault(),
                explain.model(properties.review()),
                explain.effortOrDefault(),
                explain.budgetOrDefault());
    }

    /**
     * The repository's web address for links, from the fetch URL: {@code https} only, with no credentials, query,
     * fragment, trailing slash or {@code .git}, so the browser never sees a token a fetch URL might carry. Empty for
     * anything else, and the UI then shows no links.
     */
    static Optional<String> githubUrl(String fetchUrl) {
        URI uri;
        try {
            uri = new URI(fetchUrl);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || host.isEmpty()) {
            return Optional.empty();
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.endsWith(".git")) {
            path = path.substring(0, path.length() - ".git".length());
        }
        String port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
        return Optional.of("https://" + host.toLowerCase(Locale.ROOT) + port + path);
    }
}
