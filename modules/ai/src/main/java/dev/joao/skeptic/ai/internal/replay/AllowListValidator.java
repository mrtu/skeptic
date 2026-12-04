package dev.joao.skeptic.ai.internal.replay;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Validates GitHub and Linear CLI commands against read-only allow lists (replay-format.md §Recorder). */
public final class AllowListValidator {

    private static final Set<String> GH_ALLOWED_SUBCOMMANDS = Set.of("auth", "pr", "api", "search", "repo");
    private static final Set<String> GH_PR_READ_VERBS = Set.of("view", "list", "diff", "checks", "status");
    // repo has write verbs (create, delete, edit, fork, sync, rename, archive, deploy-key), so only view
    private static final Set<String> GH_REPO_READ_VERBS = Set.of("view");
    private static final Set<String> GH_SEARCH_VERBS = Set.of("prs", "issues", "commits", "code", "repos");
    private static final Set<String> GH_GLOBAL_FLAGS = Set.of("-R", "--repo");

    // Allowed flags for gh api (REST)
    private static final Set<String> GH_API_REST_FLAGS =
            Set.of("--jq", "-q", "--paginate", "-H", "--cache", "--silent");

    // Allowed flags for gh api graphql
    private static final Set<String> GH_API_GRAPHQL_FLAGS =
            Set.of("--jq", "-q", "--paginate", "-H", "--cache", "-f", "-F", "--field", "--raw-field", "--silent");

    private static final Set<String> LINEAR_ALLOWED_SUBCOMMANDS = Set.of("issue");
    private static final Set<String> LINEAR_READ_VERBS = Set.of("view");

    /**
     * Validates a gh command. Returns empty if allowed, otherwise an error message.
     */
    private static final java.util.Set<String> AT_ME_FLAGS = java.util.Set.of(
            "--review-requested", "--reviewed-by", "--author", "--assignee", "--mentions", "--involves", "--commenter");

    private static boolean isAtMeQualifier(String arg) {
        int eq = arg.indexOf('=');
        return eq > 0 && arg.substring(eq + 1).equals("@me") && AT_ME_FLAGS.contains(arg.substring(0, eq));
    }

    public static Optional<String> validateGh(List<String> argv) {
        if (argv.isEmpty()) {
            return Optional.of("empty command");
        }

        // Check for --hostname anywhere in args (must be rejected for all commands)
        for (String arg : argv) {
            if (arg.equals("--hostname") || arg.startsWith("--hostname=")) {
                return Optional.of("--hostname not allowed");
            }
        }

        // --web opens a browser on the host, outside the sandbox
        for (String arg : argv) {
            if (arg.equals("--web") || arg.equals("-w") || arg.startsWith("--web=")) {
                return Optional.of("--web not allowed");
            }
        }

        // Check for @ file indirection in any argument value. The one exception is `@me` as the value of a
        // search qualifier flag, which gh resolves to the current user and never reads as a file
        for (int i = 0; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (isAtMeQualifier(arg) || (arg.equals("@me") && i > 0 && AT_ME_FLAGS.contains(argv.get(i - 1)))) {
                continue;
            }
            if (arg.startsWith("@")) {
                return Optional.of("@-prefixed file indirection not allowed");
            }
            // Check in flag values like -f query=@file
            if (arg.contains("=@")) {
                return Optional.of("@-prefixed file indirection not allowed");
            }
        }

        // Parse out global flags to find the subcommand
        int subcommandIndex = findSubcommandIndex(argv);
        if (subcommandIndex == -1) {
            return Optional.of("no subcommand found");
        }

        String subcommand = argv.get(subcommandIndex);
        if (!GH_ALLOWED_SUBCOMMANDS.contains(subcommand)) {
            return Optional.of("subcommand not allowed: " + subcommand);
        }

        // Create a sublist starting from the subcommand
        List<String> subcommandArgv = argv.subList(subcommandIndex, argv.size());

        return switch (subcommand) {
            case "auth" -> validateGhAuth(subcommandArgv);
            case "pr" -> validateGhPr(subcommandArgv);
            case "api" -> validateGhApi(subcommandArgv);
            case "search" -> validateVerb(subcommandArgv, GH_SEARCH_VERBS);
            case "repo" -> validateVerb(subcommandArgv, GH_REPO_READ_VERBS);
            default -> Optional.of("unknown subcommand: " + subcommand);
        };
    }

    /**
     * Finds the index of the subcommand, skipping global flags like -R/--repo.
     */
    private static int findSubcommandIndex(List<String> argv) {
        for (int i = 0; i < argv.size(); i++) {
            String arg = argv.get(i);

            // Skip global flags with values
            if (GH_GLOBAL_FLAGS.contains(arg)) {
                i++; // Skip the next argument (the value)
                continue;
            }

            // Skip global flags with = syntax
            if (arg.startsWith("--repo=")) {
                continue;
            }

            // If it doesn't start with -, it's the subcommand
            if (!arg.startsWith("-")) {
                return i;
            }
        }
        return -1;
    }

    private static Optional<String> validateVerb(List<String> argv, Set<String> allowed) {
        if (argv.size() < 2 || !allowed.contains(argv.get(1))) {
            return Optional.of(argv.get(0) + " verb not allowed: " + (argv.size() < 2 ? "(none)" : argv.get(1)));
        }
        return Optional.empty();
    }

    private static Optional<String> validateGhAuth(List<String> argv) {
        // Only gh auth status is allowed
        if (argv.size() >= 2 && argv.get(1).equals("status")) {
            return Optional.empty();
        }
        return Optional.of("only 'gh auth status' is allowed");
    }

    private static Optional<String> validateGhPr(List<String> argv) {
        if (argv.size() < 2) {
            return Optional.of("pr subcommand requires a verb");
        }

        String verb = argv.get(1);
        if (!GH_PR_READ_VERBS.contains(verb)) {
            return Optional.of("pr verb not allowed: " + verb);
        }

        return Optional.empty();
    }

    private static Optional<String> validateGhApi(List<String> argv) {
        if (argv.size() < 2) {
            return Optional.of("api requires a path or 'graphql'");
        }

        // Find the path argument by skipping flags
        String pathOrGraphql = null;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (!arg.startsWith("-")) {
                pathOrGraphql = arg;
                break;
            }
            // Skip flag values
            FlagParse flagParse = parseFlag(arg, i + 1 < argv.size() ? argv.get(i + 1) : null);
            if (flagParse.consumedNext) {
                i++; // Skip the value
            }
        }

        if (pathOrGraphql == null) {
            return Optional.of("api requires a path or 'graphql'");
        }

        if (pathOrGraphql.equals("graphql")) {
            return validateGhApiGraphql(argv);
        } else {
            return validateGhApiRest(argv, pathOrGraphql);
        }
    }

    private static Optional<String> validateGhApiRest(List<String> argv, String path) {
        // Parse and validate all flags
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);

            // Skip the path itself
            if (arg.equals(path)) {
                continue;
            }

            // Parse flag
            if (arg.startsWith("-")) {
                FlagParse flagParse = parseFlag(arg, i + 1 < argv.size() ? argv.get(i + 1) : null);

                // Check if flag is allowed for REST
                String flagName = flagParse.name;
                if (!GH_API_REST_FLAGS.contains(flagName)) {
                    // Special check for disallowed flags
                    if (flagName.equals("-X") || flagName.equals("--method")) {
                        // Only GET is allowed
                        String method = flagParse.value != null ? flagParse.value.toUpperCase(Locale.ROOT) : "GET";
                        if (!method.equals("GET")) {
                            return Optional.of("-X/--method must be GET, got: " + method);
                        }
                        // Skip next arg if separate value
                        if (flagParse.consumedNext) {
                            i++;
                        }
                        continue;
                    } else if (flagName.equals("--input")) {
                        return Optional.of("--input not allowed");
                    } else if (flagName.equals("-f")
                            || flagName.equals("-F")
                            || flagName.equals("--field")
                            || flagName.equals("--raw-field")) {
                        return Optional.of(flagName + " not allowed on non-GraphQL endpoints");
                    } else {
                        return Optional.of("flag not allowed: " + flagName);
                    }
                }

                // Check for method-override headers
                if (flagName.equals("-H") && flagParse.value != null) {
                    String headerLower = flagParse.value.toLowerCase(Locale.ROOT);
                    if (headerLower.contains("x-http-method-override") || headerLower.contains("x-method-override")) {
                        return Optional.of("method-override headers not allowed");
                    }
                }

                // Skip next arg if the flag consumed it
                if (flagParse.consumedNext) {
                    i++;
                }
            }
        }

        // Validate and normalize path
        Optional<String> pathError = validateApiPath(path);
        if (pathError.isPresent()) {
            return pathError;
        }

        return Optional.empty();
    }

    /**
     * Validates that the API path is allowed (graphql or repos/...) and doesn't contain traversal.
     */
    private static Optional<String> validateApiPath(String path) {
        // Reject absolute URLs
        if (path.startsWith("http://") || path.startsWith("https://")) {
            return Optional.of("absolute URLs not allowed");
        }

        // Normalize the path - decode URL encoding and resolve ..
        String normalized;
        try {
            normalized = URLDecoder.decode(path, StandardCharsets.UTF_8);
        } catch (Exception e) {
            normalized = path;
        }

        // Check for .. segments
        if (normalized.contains("..")) {
            return Optional.of("path traversal (..) not allowed");
        }

        // Split into segments and check for traversal
        List<String> resolvedSegments = new ArrayList<>();
        for (String segment : normalized.split("/", -1)) {
            if (segment.equals("..")) {
                if (!resolvedSegments.isEmpty()) {
                    resolvedSegments.remove(resolvedSegments.size() - 1);
                }
            } else if (!segment.equals(".") && !segment.isEmpty()) {
                resolvedSegments.add(segment);
            }
        }

        // Check if the resolved path starts with allowed prefixes
        String resolvedPath = String.join("/", resolvedSegments);
        if (!resolvedPath.equals("graphql") && !resolvedPath.startsWith("repos/")) {
            return Optional.of("path must be 'graphql' or 'repos/...', got: " + path);
        }

        return Optional.empty();
    }

    /**
     * Parses a flag into its name and value.
     */
    private static FlagParse parseFlag(String arg, @Nullable String nextArg) {
        // Handle --flag=value
        if (arg.contains("=")) {
            int eqIndex = arg.indexOf('=');
            String name = arg.substring(0, eqIndex);
            String value = arg.substring(eqIndex + 1);
            return new FlagParse(name, value, false);
        }

        // Handle -Xvalue (single-dash with value concatenated)
        if (arg.startsWith("-") && !arg.startsWith("--") && arg.length() > 2) {
            String name = arg.substring(0, 2);
            String value = arg.substring(2);
            return new FlagParse(name, value, false);
        }

        // Handle -X value or --flag value (separate)
        return new FlagParse(arg, nextArg, true);
    }

    private record FlagParse(String name, @Nullable String value, boolean consumedNext) {}

    private static Optional<String> validateGhApiGraphql(List<String> argv) {
        // Parse and validate all flags
        String query = null;

        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);

            // Skip "graphql" itself
            if (i == 1) {
                continue;
            }

            if (arg.startsWith("-")) {
                FlagParse flagParse = parseFlag(arg, i + 1 < argv.size() ? argv.get(i + 1) : null);
                String flagName = flagParse.name;

                // Check if flag is allowed for GraphQL
                if (!GH_API_GRAPHQL_FLAGS.contains(flagName)) {
                    return Optional.of("flag not allowed: " + flagName);
                }

                // Extract query value
                if ((flagName.equals("-f")
                                || flagName.equals("-F")
                                || flagName.equals("--field")
                                || flagName.equals("--raw-field"))
                        && flagParse.value != null
                        && flagParse.value.startsWith("query=")) {
                    // gh may honour either copy, so a second query could hide a mutation from this check
                    if (query != null) {
                        return Optional.of("more than one GraphQL query");
                    }
                    query = flagParse.value.substring("query=".length());
                }

                // Skip next arg if the flag consumed it
                if (flagParse.consumedNext) {
                    i++;
                }
            }
        }

        if (query == null) {
            return Optional.of("GraphQL query not found");
        }

        // Check for @ file indirection in query value
        if (query.startsWith("@")) {
            return Optional.of("@-prefixed file indirection could hide mutation");
        }

        // Tokenize and validate the query
        return validateGraphqlQuery(query);
    }

    /**
     * Validates a GraphQL query - rejects if any operation is a mutation.
     */
    private static Optional<String> validateGraphqlQuery(String query) {
        // Tokenize the query properly
        List<Token> tokens = tokenizeGraphql(query);

        // Look for operation keywords
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.type == TokenType.KEYWORD) {
                String keyword = token.value.toLowerCase(Locale.ROOT);
                // subscription is not a write, but GitHub has none and it opens a long-lived stream
                if (keyword.equals("mutation") || keyword.equals("subscription")) {
                    return Optional.of("GraphQL mutation not allowed");
                }
            }
        }

        return Optional.empty();
    }

    /**
     * Tokenizes GraphQL query, stripping comments and string literals.
     */
    private static List<Token> tokenizeGraphql(String query) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < query.length()) {
            char c = query.charAt(i);

            // Skip whitespace
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }

            // Skip comments (#...)
            if (c == '#') {
                while (i < query.length() && query.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }

            // Handle block strings ("""...""")
            if (i + 2 < query.length()
                    && query.charAt(i) == '"'
                    && query.charAt(i + 1) == '"'
                    && query.charAt(i + 2) == '"') {
                i += 3;
                // Skip until closing """
                while (i + 2 < query.length()) {
                    if (query.charAt(i) == '"' && query.charAt(i + 1) == '"' && query.charAt(i + 2) == '"') {
                        i += 3;
                        break;
                    }
                    i++;
                }
                tokens.add(new Token(TokenType.STRING, ""));
                continue;
            }

            // Handle regular string literals ("...")
            if (c == '"') {
                i++;
                while (i < query.length()) {
                    if (query.charAt(i) == '\\') {
                        i += 2; // Skip escaped character
                    } else if (query.charAt(i) == '"') {
                        i++;
                        break;
                    } else {
                        i++;
                    }
                }
                tokens.add(new Token(TokenType.STRING, ""));
                continue;
            }

            // Handle keywords and identifiers
            if (Character.isLetter(c) || c == '_') {
                StringBuilder word = new StringBuilder();
                while (i < query.length() && (Character.isLetterOrDigit(query.charAt(i)) || query.charAt(i) == '_')) {
                    word.append(query.charAt(i));
                    i++;
                }
                tokens.add(new Token(TokenType.KEYWORD, word.toString()));
                continue;
            }

            // Handle punctuation
            if ("{}()[],:=@$!".indexOf(c) != -1) {
                tokens.add(new Token(TokenType.PUNCTUATION, String.valueOf(c)));
                i++;
                continue;
            }

            // Skip other characters
            i++;
        }
        return tokens;
    }

    private enum TokenType {
        KEYWORD,
        STRING,
        PUNCTUATION
    }

    private record Token(TokenType type, String value) {}

    /**
     * Validates a linear command. Returns empty if allowed, otherwise an error message.
     */
    public static Optional<String> validateLinear(List<String> argv) {
        if (argv.isEmpty()) {
            return Optional.of("empty command");
        }

        String subcommand = argv.get(0);

        if (!LINEAR_ALLOWED_SUBCOMMANDS.contains(subcommand)) {
            return Optional.of("subcommand not allowed: " + subcommand);
        }

        if (subcommand.equals("issue")) {
            return validateLinearIssue(argv);
        }

        return Optional.empty();
    }

    private static Optional<String> validateLinearIssue(List<String> argv) {
        if (argv.size() < 2) {
            return Optional.of("issue subcommand requires a verb");
        }

        String verb = argv.get(1);
        if (!LINEAR_READ_VERBS.contains(verb)) {
            return Optional.of("issue verb not allowed: " + verb);
        }

        return Optional.empty();
    }

    private AllowListValidator() {}
}
