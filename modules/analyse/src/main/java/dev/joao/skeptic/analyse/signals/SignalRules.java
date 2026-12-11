package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.analyse.internal.changes.Glob;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The name rules the signals match code and paths against, tunable without code changes. The defaults are in the
 * resource {@code dev/joao/skeptic/analyse/internal/signals/signal-rules.json}, and {@link #parse} reads other rules
 * of the same shape. Every key is required:
 *
 * <ul>
 *   <li>{@code daoTypeNames}: simple-name globs ({@code *} only) of DAO types, such as {@code *Dao}.
 *       {@code daoPackages}: package segments whose types are DAOs, such as {@code dao}
 *   <li>{@code queryTypes}: qualified names of query APIs (JDBI, JDBC) whose calls in a loop are queries
 *   <li>{@code httpTypes}: qualified names of HTTP clients, {@code httpTypeNames}: simple-name globs of more
 *   <li>{@code timeoutMethods}: method names that set a timeout on a client or a request
 *   <li>{@code tenantParameterNames} and {@code tenantParameterTypes}: a DAO method parameter with one of these
 *       names (any case) or simple type names scopes it to a tenant
 *   <li>{@code loopMethods}: methods whose function argument runs once per element, such as {@code forEach}
 *   <li>{@code broadCatchTypes}: simple names of the exception types a broad catch names
 *   <li>{@code disablingAnnotations}: simple names of the annotations that disable a test
 *   <li>{@code todoMarkers} and {@code ticketPattern}: comment markers, and a regular expression for the ticket
 *       reference that excuses one
 *   <li>{@code highFanInCallers}: more direct callers than this makes a changed method high fan-in
 *   <li>path globs ({@link Glob}): {@code configFiles}, {@code schemaFiles}, {@code migrationFiles},
 *       {@code mavenLockFiles}, {@code buildFiles}, {@code packageFiles}, and {@code externalLabelPrefixes}, the
 *       Bazel repositories of third-party code
 * </ul>
 */
public final class SignalRules {
    private static final String RESOURCE = "/dev/joao/skeptic/analyse/internal/signals/signal-rules.json";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final List<Pattern> daoTypeNames;
    private final Set<String> daoPackages;
    private final Set<String> queryTypes;
    private final Set<String> httpTypes;
    private final List<Pattern> httpTypeNames;
    private final Set<String> timeoutMethods;
    private final Set<String> tenantParameterNames;
    private final Set<String> tenantParameterTypes;
    private final Set<String> loopMethods;
    private final Set<String> broadCatchTypes;
    private final Set<String> disablingAnnotations;
    private final List<String> todoMarkers;
    private final Pattern ticketPattern;
    private final int highFanInCallers;
    private final List<Glob> configFiles;
    private final List<Glob> schemaFiles;
    private final List<Glob> migrationFiles;
    private final List<Glob> mavenLockFiles;
    private final List<Glob> buildFiles;
    private final List<Glob> packageFiles;
    private final List<String> externalLabelPrefixes;

    private SignalRules(JsonNode root) {
        daoTypeNames = names(root, "daoTypeNames").stream()
                .map(SignalRules::simpleGlob)
                .toList();
        daoPackages = Set.copyOf(names(root, "daoPackages"));
        queryTypes = Set.copyOf(names(root, "queryTypes"));
        httpTypes = Set.copyOf(names(root, "httpTypes"));
        httpTypeNames = names(root, "httpTypeNames").stream()
                .map(SignalRules::simpleGlob)
                .toList();
        timeoutMethods = Set.copyOf(names(root, "timeoutMethods"));
        tenantParameterNames = Set.copyOf(names(root, "tenantParameterNames").stream()
                .map(n -> n.toLowerCase(Locale.ROOT))
                .toList());
        tenantParameterTypes = Set.copyOf(names(root, "tenantParameterTypes"));
        loopMethods = Set.copyOf(names(root, "loopMethods"));
        broadCatchTypes = Set.copyOf(names(root, "broadCatchTypes"));
        disablingAnnotations = Set.copyOf(names(root, "disablingAnnotations"));
        todoMarkers = names(root, "todoMarkers");
        String ticket = text(root, "ticketPattern");
        try {
            ticketPattern = Pattern.compile(ticket);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("bad ticketPattern: " + e.getDescription(), e);
        }
        JsonNode fanIn = root.get("highFanInCallers");
        if (fanIn == null || !fanIn.isInt() || fanIn.intValue() < 1) {
            throw new IllegalArgumentException("highFanInCallers must be a positive integer");
        }
        highFanInCallers = fanIn.intValue();
        configFiles = globs(root, "configFiles");
        schemaFiles = globs(root, "schemaFiles");
        migrationFiles = globs(root, "migrationFiles");
        mavenLockFiles = globs(root, "mavenLockFiles");
        buildFiles = globs(root, "buildFiles");
        packageFiles = globs(root, "packageFiles");
        externalLabelPrefixes = names(root, "externalLabelPrefixes");
    }

    /** The rules in {@code signal-rules.json}. */
    public static SignalRules defaults() {
        try (InputStream in = SignalRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Rules from JSON in the shape of {@code signal-rules.json}.
     *
     * @throws IllegalArgumentException when the JSON is malformed, a key is missing or of the wrong type, a glob or
     *     the ticket pattern is invalid
     */
    public static SignalRules parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("signal rules are not valid JSON: " + e.getOriginalMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("signal rules must be a JSON object");
        }
        return new SignalRules(root);
    }

    private static List<String> names(JsonNode root, String key) {
        JsonNode node = root.get(key);
        if (node == null || !node.isArray()) {
            throw new IllegalArgumentException("signal rules need an array '" + key + "'");
        }
        Set<String> out = new LinkedHashSet<>();
        for (JsonNode item : node) {
            if (!item.isString() || item.asString().isBlank()) {
                throw new IllegalArgumentException("'" + key + "' holds a value that is not a non-blank string");
            }
            out.add(item.asString());
        }
        return List.copyOf(out);
    }

    private static String text(JsonNode root, String key) {
        JsonNode node = root.get(key);
        if (node == null || !node.isString() || node.asString().isEmpty()) {
            throw new IllegalArgumentException("signal rules need a string '" + key + "'");
        }
        return node.asString();
    }

    private static List<Glob> globs(JsonNode root, String key) {
        List<Glob> out = new ArrayList<>();
        for (String g : names(root, key)) {
            out.add(Glob.of(g));
        }
        return List.copyOf(out);
    }

    private static Pattern simpleGlob(String glob) {
        String[] parts = glob.split("\\*", -1);
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                re.append("[^.$]*");
            }
            re.append(Pattern.quote(parts[i]));
        }
        return Pattern.compile(re.toString());
    }

    /** The simple name of the type that declares {@code id}: the part after the last {@code .} and {@code $}. */
    public static String simpleTypeName(SymbolId id) {
        String type = id.typeName();
        return type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1);
    }

    /** The member's name without its parameters, empty for a type. */
    public static String memberName(SymbolId id) {
        String member = id.member();
        int paren = member.indexOf('(');
        return paren < 0 ? member : member.substring(0, paren);
    }

    /** The qualified type that declares {@code id}, with nested types joined by {@code .}. */
    private static String qualifiedType(SymbolId id) {
        return id.typeName().replace('$', '.');
    }

    /** True when {@code id} is declared by a DAO: a type matching {@code daoTypeNames} or in a {@code daoPackages}. */
    public boolean isDao(SymbolId id) {
        String simple = simpleTypeName(id);
        if (daoTypeNames.stream().anyMatch(p -> p.matcher(simple).matches())) {
            return true;
        }
        String type = id.typeName();
        int lastDot = type.lastIndexOf('.');
        if (lastDot < 0) {
            return false;
        }
        for (String segment : type.substring(0, lastDot).split("\\.", -1)) {
            if (daoPackages.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code id} runs a query: declared by a DAO or one of {@code queryTypes}. */
    public boolean isQuery(SymbolId id) {
        return isDao(id) || queryTypes.contains(qualifiedType(id));
    }

    /** True when {@code id} is declared by an HTTP client of {@code httpTypes} or {@code httpTypeNames}. */
    public boolean isHttp(SymbolId id) {
        if (httpTypes.contains(qualifiedType(id))) {
            return true;
        }
        String simple = simpleTypeName(id);
        return httpTypeNames.stream().anyMatch(p -> p.matcher(simple).matches());
    }

    /** True for a method name that sets a timeout. */
    public boolean isTimeoutMethod(String name) {
        return timeoutMethods.contains(name);
    }

    /** The timeout method names, for a lexical search. */
    public Set<String> timeoutMethods() {
        return timeoutMethods;
    }

    /** True for a parameter that scopes a call to a tenant, by its name (any case) or its type's simple name. */
    public boolean isTenantParameter(String type, String name) {
        String simpleType = type.replaceAll("<.*", "").replaceAll("\\[]", "").trim();
        simpleType = simpleType.substring(simpleType.lastIndexOf('.') + 1);
        return tenantParameterNames.contains(name.toLowerCase(Locale.ROOT))
                || tenantParameterTypes.contains(simpleType);
    }

    /** True for a method whose function argument runs once per element. */
    public boolean isLoopMethod(String name) {
        return loopMethods.contains(name);
    }

    /** True for an exception type named as written, simple or {@code java.lang.} qualified, that a broad catch names. */
    public boolean isBroadCatchType(String type) {
        String t = type.startsWith("java.lang.") ? type.substring("java.lang.".length()) : type;
        return broadCatchTypes.contains(t);
    }

    /** True for an annotation name, simple or qualified, that disables a test. */
    public boolean isDisablingAnnotation(String name) {
        return disablingAnnotations.contains(name.substring(name.lastIndexOf('.') + 1));
    }

    /** The comment markers of a {@code todo-without-ticket}. */
    public List<String> todoMarkers() {
        return todoMarkers;
    }

    /** True when the text names a ticket. */
    public boolean namesTicket(CharSequence text) {
        return ticketPattern.matcher(text).find();
    }

    /** More direct callers than this makes a changed method high fan-in. */
    public int highFanInCallers() {
        return highFanInCallers;
    }

    public boolean isConfigFile(RepoPath path) {
        return matches(configFiles, path);
    }

    public boolean isSchemaFile(RepoPath path) {
        return matches(schemaFiles, path);
    }

    public boolean isMigrationFile(RepoPath path) {
        return matches(migrationFiles, path);
    }

    public boolean isMavenLockFile(RepoPath path) {
        return matches(mavenLockFiles, path);
    }

    public boolean isBuildFile(RepoPath path) {
        return matches(buildFiles, path);
    }

    public boolean isPackageFile(RepoPath path) {
        return matches(packageFiles, path);
    }

    /** The Bazel repository prefixes of third-party labels, such as {@code @maven//}. */
    public List<String> externalLabelPrefixes() {
        return externalLabelPrefixes;
    }

    private static boolean matches(List<Glob> globs, RepoPath path) {
        return globs.stream().anyMatch(g -> g.matches(path));
    }
}
