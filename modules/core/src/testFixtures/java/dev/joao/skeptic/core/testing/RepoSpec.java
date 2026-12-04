package dev.joao.skeptic.core.testing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small repository history described in code, which both {@link InMemoryGit} and the real {@code git}
 * module can build. Each commit lists its full tree. Content containing a NUL character is binary.
 *
 * <pre>{@code
 * RepoSpec spec = RepoSpec.builder()
 *         .commit("c1", List.of(), Map.of("a.txt", "one\n"))
 *         .commit("c2", List.of("c1"), Map.of("a.txt", "one\ntwo\n"))
 *         .ref("master", "c2")
 *         .build();
 * }</pre>
 */
public record RepoSpec(List<CommitSpec> commits, Map<String, String> refs) {
    public RepoSpec {
        commits = List.copyOf(commits);
        refs = Map.copyOf(refs);
    }

    /**
     * A commit with a name unique within the spec, parent names, and the full tree (path to content).
     *
     * @param modes file modes (octal: 100644, 100755, 120000, 160000). Files not in this map default to 100644
     */
    public record CommitSpec(String name, List<String> parents, Map<String, String> tree, Map<String, String> modes) {
        public CommitSpec {
            parents = List.copyOf(parents);
            tree = Map.copyOf(tree);
            modes = Map.copyOf(modes);
        }

        public CommitSpec(String name, List<String> parents, Map<String, String> tree) {
            this(name, parents, tree, Map.of());
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final List<CommitSpec> commits = new ArrayList<>();
        private final Map<String, String> refs = new LinkedHashMap<>();

        public Builder commit(String name, List<String> parents, Map<String, String> tree) {
            commits.add(new CommitSpec(name, parents, tree, Map.of()));
            return this;
        }

        /** A commit with explicit file modes. */
        public Builder commit(String name, List<String> parents, Map<String, String> tree, Map<String, String> modes) {
            commits.add(new CommitSpec(name, parents, tree, modes));
            return this;
        }

        /** A commit whose tree is its single parent's with some files changed ({@code null}-free: use {@link #without}). */
        public Builder change(String name, String parent, Map<String, String> changes) {
            Map<String, String> tree = new LinkedHashMap<>(treeOf(parent));
            tree.putAll(changes);
            return commit(name, List.of(parent), tree);
        }

        /** A commit that deletes files from its parent's tree. */
        public Builder without(String name, String parent, String... paths) {
            Map<String, String> tree = new LinkedHashMap<>(treeOf(parent));
            for (String p : paths) {
                tree.remove(p);
            }
            return commit(name, List.of(parent), tree);
        }

        /** A commit that renames a file, optionally with new content. */
        public Builder rename(String name, String parent, String from, String to, String content) {
            Map<String, String> tree = new LinkedHashMap<>(treeOf(parent));
            tree.remove(from);
            tree.put(to, content);
            return commit(name, List.of(parent), tree);
        }

        public Builder ref(String ref, String commit) {
            refs.put(ref, commit);
            return this;
        }

        private Map<String, String> treeOf(String name) {
            return commits.stream()
                    .filter(c -> c.name().equals(name))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown commit " + name))
                    .tree();
        }

        public RepoSpec build() {
            return new RepoSpec(commits, refs);
        }
    }
}
