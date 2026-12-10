package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.analyse.internal.changes.Glob;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ordered path rules that give a file its {@link Layer} and the {@code /code-review} skill references that apply to
 * it. The defaults are in the resource {@code analyse/changes/layers.json}. The first layer rule with a matching glob
 * wins, and a path no rule matches gets the fallback layer. Every reference rule with a matching glob applies.
 *
 * <p>Globs follow {@link Glob}: one without a {@code /} matches the file name in any directory.
 */
public final class LayerRules {
    private static final String RESOURCE = "/analyse/changes/layers.json";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * @param globs paths the layer applies to
     * @param testNames paths that name a test, such as {@code *Test.java}, which count only when the index does not
     *     say the file holds no test method
     * @param except paths the rule never applies to, such as code under a {@code docs} directory
     */
    private record Rule(Layer layer, List<Glob> globs, List<Glob> testNames, List<Glob> except) {
        boolean matches(RepoPath path, Optional<Boolean> holdsTests) {
            if (except.stream().anyMatch(g -> g.matches(path))) {
                return false;
            }
            if (globs.stream().anyMatch(g -> g.matches(path))) {
                return true;
            }
            return holdsTests.orElse(true) && testNames.stream().anyMatch(g -> g.matches(path));
        }
    }

    private record Reference(String reference, List<Glob> globs) {}

    private final List<Rule> rules;
    private final Layer fallback;
    private final List<Reference> references;

    private LayerRules(List<Rule> rules, Layer fallback, List<Reference> references) {
        this.rules = List.copyOf(rules);
        this.fallback = fallback;
        this.references = List.copyOf(references);
    }

    /** The rules in {@code analyse/changes/layers.json}. */
    public static LayerRules defaults() {
        try (InputStream in = LayerRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Rules from JSON in the shape of {@code layers.json}.
     *
     * @throws IllegalArgumentException when the JSON is malformed, a field is missing or of the wrong type, a glob is
     *     unsupported, or two layers share a name
     */
    public static LayerRules parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("layer rules are not JSON: " + e.getOriginalMessage(), e);
        }
        List<Rule> rules = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode node : array(root, "layers")) {
            Layer layer = layer(node);
            if (!names.add(layer.name())) {
                throw new IllegalArgumentException("layer named twice: " + layer.name());
            }
            List<Glob> testNames = optionalGlobs(node, "testNamePaths");
            if (!testNames.isEmpty() && !layer.testOnly()) {
                throw new IllegalArgumentException("testNamePaths on a layer that is not test-only: " + node);
            }
            rules.add(new Rule(layer, globs(node), testNames, optionalGlobs(node, "except")));
        }
        Layer fallback = layer(object(root, "fallback"));
        if (names.contains(fallback.name())) {
            throw new IllegalArgumentException("the fallback layer is also a rule: " + fallback.name());
        }
        List<Reference> references = new ArrayList<>();
        for (JsonNode node : array(root, "references")) {
            references.add(new Reference(text(node, "reference"), globs(node)));
        }
        return new LayerRules(rules, fallback, references);
    }

    /** The layer of the first rule matching the path, or the fallback layer, by the path alone. */
    public Layer layer(RepoPath path) {
        return layer(path, Optional.empty());
    }

    /**
     * The layer of the first rule matching the path, or the fallback layer.
     *
     * @param holdsTests whether the index lists a test method in the file, absent when it can't tell (not indexed,
     *     or not a Java file it holds). When false, a test-only rule's {@code testNamePaths} do not match, so
     *     {@code ABTest.java} without tests is not a test
     */
    public Layer layer(RepoPath path, Optional<Boolean> holdsTests) {
        for (Rule rule : rules) {
            if (rule.matches(path, holdsTests)) {
                return rule.layer();
            }
        }
        return fallback;
    }

    /** The skill references whose rules match the path, in rule order, each once. */
    public List<String> skillReferences(RepoPath path) {
        Set<String> out = new LinkedHashSet<>();
        for (Reference reference : references) {
            if (reference.globs().stream().anyMatch(g -> g.matches(path))) {
                out.add(reference.reference());
            }
        }
        return List.copyOf(out);
    }

    /** Every layer in rule order, the fallback last. */
    public List<Layer> layers() {
        List<Layer> out = new ArrayList<>(rules.stream().map(Rule::layer).toList());
        out.add(fallback);
        return List.copyOf(out);
    }

    private static Layer layer(JsonNode node) {
        JsonNode weight = node.get("weight");
        if (weight == null || !weight.isNumber()) {
            throw new IllegalArgumentException("layer without a numeric weight: " + node);
        }
        return new Layer(text(node, "name"), weight.asDouble(), flag(node, "testOnly"), flag(node, "docsOnly"));
    }

    private static boolean flag(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null) {
            return false;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(field + " is not a boolean: " + node);
        }
        return value.asBoolean();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException("missing text field " + field + ": " + node);
        }
        return value.asString();
    }

    private static List<Glob> globs(JsonNode node) {
        List<Glob> globs = new ArrayList<>();
        for (JsonNode glob : array(node, "paths")) {
            if (!glob.isString()) {
                throw new IllegalArgumentException("a path glob is not text: " + node);
            }
            globs.add(Glob.of(glob.asString()));
        }
        if (globs.isEmpty()) {
            throw new IllegalArgumentException("a rule without paths: " + node);
        }
        return globs;
    }

    private static List<Glob> optionalGlobs(JsonNode node, String field) {
        if (node.get(field) == null) {
            return List.of();
        }
        List<Glob> globs = new ArrayList<>();
        for (JsonNode glob : array(node, field)) {
            if (!glob.isString()) {
                throw new IllegalArgumentException("a path glob is not text: " + node);
            }
            globs.add(Glob.of(glob.asString()));
        }
        return globs;
    }

    private static JsonNode object(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isObject()) {
            throw new IllegalArgumentException("missing object " + field);
        }
        return value;
    }

    private static List<JsonNode> array(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isArray()) {
            throw new IllegalArgumentException("missing array " + field);
        }
        List<JsonNode> out = new ArrayList<>();
        value.forEach(out::add);
        return out;
    }
}
