package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.api.overlay.OverlayFeature;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.overlay.OverlayModule;
import dev.joao.skeptic.overlay.apply.OverlayCommands;
import dev.joao.skeptic.overlay.propose.CheckoutHead;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.read.OverlayReader;
import dev.joao.skeptic.store.ModuleSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * The overlay (DESIGN §9.6, §10): its schema, the reader as {@code OverlayQuery} and {@code OverlaySurfaces}, the
 * proposal store as {@code Proposals} and so the {@code ProposalSink} {@code McpWiring} hands the overlay tools, and
 * the write-back command lines for WF-6.
 *
 * <p>Properties, bound into {@link OverlayProperties} and checked at start-up. Each path must be absolute, or the app
 * does not start:
 *
 * <ul>
 *   <li>{@code skeptic.overlay.checkout}: the overlay's netspring checkout, the directory the reader reads and the
 *       proposals are validated against (its head). Its parent is the CLI's {@code OVERLAY_CHECKOUT_BASE}, so its name
 *       is {@code netspring} for writes. Absent, or not a directory, the overlay is off: no reader, no proposal store,
 *       no overlay notes on symbols, and the overlay endpoints answer 503 with the reason {@link OverlayFeature} holds
 *   <li>{@code skeptic.overlay.repo-overlays}, {@code skeptic.overlay.cli} (default
 *       {@code <repo-overlays>/bin/overlay}), {@code skeptic.overlay.g-commit} and {@code skeptic.overlay.git} (default
 *       {@code /usr/bin/git}): the write-back. With all of them usable, an {@link OverlayCommands} bean builds every
 *       command WF-6 runs. Nothing here runs one
 * </ul>
 *
 * <p>The schema migrates whether the overlay is on or not, so proposals stored while it was on stay readable.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OverlayWiring.OverlayProperties.class)
public class OverlayWiring {

    /** {@code skeptic.overlay}. */
    static final String PREFIX = "skeptic.overlay";

    /**
     * {@code skeptic.overlay.*}, every one optional.
     *
     * @param checkout the overlay's netspring checkout
     * @param repoOverlays the {@code repo-overlays} working tree
     * @param cli {@code repo-overlays/bin/overlay}, by default under {@code repoOverlays}
     * @param gCommit the user's {@code g_commit}
     * @param git the git executable the write-back's status and add run
     */
    @ConfigurationProperties(PREFIX)
    public record OverlayProperties(
            @Nullable Path checkout,
            @Nullable Path repoOverlays,
            @Nullable Path cli,
            @Nullable Path gCommit,
            @DefaultValue("/usr/bin/git") Path git) {
        public OverlayProperties {
            absolute("checkout", checkout);
            absolute("repo-overlays", repoOverlays);
            absolute("cli", cli);
            absolute("g-commit", gCommit);
            absolute("git", git);
        }

        private static void absolute(String name, @Nullable Path path) {
            if (path != null && !path.isAbsolute()) {
                throw new IllegalArgumentException(PREFIX + "." + name + " must be an absolute path: " + path);
            }
        }

        /** Nothing configured. */
        static OverlayProperties none() {
            return new OverlayProperties(null, null, null, null, Path.of("/usr/bin/git"));
        }

        /** The {@code overlay} CLI: as configured, else {@code bin/overlay} in {@code repo-overlays}. */
        Optional<Path> overlayCli() {
            if (cli != null) {
                return Optional.of(cli);
            }
            return Optional.ofNullable(repoOverlays).map(r -> r.resolve("bin").resolve("overlay"));
        }

        /** The checkout, when it is on. */
        Path checkoutPath() {
            if (checkout == null) {
                throw new IllegalStateException(PREFIX + ".checkout is not set");
            }
            return checkout;
        }
    }

    /** On or off, with the reason, from the properties and the file system as they are at start-up. */
    static OverlayFeature feature(OverlayProperties p) {
        Path checkout = p.checkout();
        if (checkout == null) {
            return OverlayFeature.off(PREFIX + ".checkout is not set");
        }
        if (!Files.isDirectory(checkout)) {
            return OverlayFeature.off(PREFIX + ".checkout " + checkout + " is not a directory");
        }
        return new OverlayFeature(Optional.empty(), writesOff(p, checkout));
    }

    private static Optional<String> writesOff(OverlayProperties p, Path checkout) {
        Path name = checkout.getFileName();
        if (name == null || !name.toString().equals(OverlayCommands.REPO)) {
            return Optional.of(PREFIX + ".checkout must be named " + OverlayCommands.REPO
                    + ", as the overlay CLI finds it in OVERLAY_CHECKOUT_BASE");
        }
        if (checkout.getParent() == null) {
            return Optional.of(PREFIX + ".checkout has no parent to be OVERLAY_CHECKOUT_BASE");
        }
        Path repo = p.repoOverlays();
        if (repo == null) {
            return Optional.of(PREFIX + ".repo-overlays is not set");
        }
        if (!Files.isDirectory(repo)) {
            return Optional.of(PREFIX + ".repo-overlays " + repo + " is not a directory");
        }
        Path gCommit = p.gCommit();
        if (gCommit == null) {
            return Optional.of(PREFIX + ".g-commit is not set");
        }
        Optional<Path> cli = p.overlayCli();
        for (var named : java.util.List.of(
                java.util.Map.entry("cli", cli.orElseThrow()),
                java.util.Map.entry("g-commit", gCommit),
                java.util.Map.entry("git", p.git()))) {
            Path file = named.getValue();
            if (!Files.isRegularFile(file) || !Files.isExecutable(file)) {
                return Optional.of(PREFIX + "." + named.getKey() + " " + file + " is not an executable file");
            }
        }
        return Optional.empty();
    }

    /** Migrates {@code overlay_proposal} and {@code overlay_finding_out}, after the jobs, workflows and findings. */
    @Bean
    ModuleSchema overlaySchema() {
        return OverlayModule.SCHEMA;
    }

    /** Whether the overlay is on, and why not. Logged once, served to {@code /api/meta} and the overlay endpoints. */
    @Bean
    OverlayFeature overlayFeature(OverlayProperties properties) {
        OverlayFeature feature = feature(properties);
        feature.off()
                .ifPresentOrElse(
                        why -> log.info("Overlay off: {}", why),
                        () -> feature.writesOff()
                                .ifPresentOrElse(
                                        why -> log.info(
                                                "Overlay on at {}, write-back off: {}", properties.checkoutPath(), why),
                                        () -> log.info(
                                                "Overlay on at {}, with write-back", properties.checkoutPath())));
        return feature;
    }

    /** The properties as the condition sees them, before any bean exists. A bad value fails the start here too. */
    static OverlayProperties bind(ConditionContext context) {
        return Binder.get(context.getEnvironment())
                .bind(PREFIX, OverlayProperties.class)
                .orElseGet(OverlayProperties::none);
    }

    /** True when the overlay is on. */
    static final class OverlayOn implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return feature(bind(context)).on();
        }
    }

    /** True when the write-back is configured too. */
    static final class OverlayWritesOn implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return feature(bind(context)).writes();
        }
    }

    /** The reader and the proposal store, only when the overlay is on. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(OverlayOn.class)
    static class Reads {

        /**
         * The overlay as the code sees it: {@code OverlayQuery} for the plan, the MCP {@code overlay} tool and the
         * symbol notes, {@code OverlaySurfaces} for the analyse job. Reads files only, on first use.
         */
        @Bean
        OverlayReader overlayReader(
                OverlayProperties properties, GitObjects gitObjects, CodeFacts codeFacts, Clock clock) {
            return new OverlayReader(properties.checkoutPath(), gitObjects, codeFacts, clock);
        }

        /**
         * OVL-2's store, validating against the checkout's head. It is the {@code ProposalSink} the MCP overlay tools
         * hand proposals to, in place of {@code RejectingProposalSink}.
         */
        @Bean
        Proposals overlayProposals(
                StoreWiring.MigratedSchema migrated,
                DataSource dataSource,
                OverlayReader reader,
                OverlayProperties properties,
                GitObjects gitObjects,
                LineMapper lineMapper,
                CodeFacts codeFacts,
                Clock clock,
                UlidGenerator ids) {
            Path checkout = properties.checkoutPath();
            ProposalSources sources =
                    new ProposalSources(reader, checkout, gitObjects, lineMapper, codeFacts, CheckoutHead.of(checkout));
            return OverlayModule.proposals(dataSource, sources, clock, ids);
        }
    }

    /** The write-back command lines, only when every path is usable. Built here, run by WF-6. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(OverlayWritesOn.class)
    static class Writes {
        @Bean
        OverlayCommands overlayCommands(OverlayProperties properties) {
            Path checkout = properties.checkoutPath();
            Path base = checkout.getParent();
            Path repo = properties.repoOverlays();
            Path gCommit = properties.gCommit();
            if (base == null || repo == null || gCommit == null) {
                throw new IllegalStateException("the overlay write-back is not configured");
            }
            return new OverlayCommands(new OverlayCommands.OverlayPaths(
                    properties.overlayCli().orElseThrow(), gCommit, properties.git(), repo, base));
        }
    }
}
