package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.BearerAuthenticator;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.McpProtocol;
import dev.joao.skeptic.app.mcp.McpToolCatalog;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.app.mcp.ToolCallRunner;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import dev.joao.skeptic.mcp.nav.CompileErrorSource;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.submit.StoredCounts;
import dev.joao.skeptic.mcp.submit.SubmitTools;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The MCP server (DESIGN §8): job tokens, the tool registry over the app's ports, and the transport that
 * {@code McpController} serves at {@code /mcp}.
 *
 * <p>The ports are beans of other wiring classes, looked up by type. While any port the tools need is missing, the
 * transport answers 503 to authenticated requests instead of failing the whole context. Until the overlay module
 * provides a {@link ProposalSink}, the overlay tools stay off and a sink that rejects everything stands in. The
 * navigation tools read {@code CodeWiring}'s code intelligence beans.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class McpWiring {

    /**
     * Issues and revokes the per-job tokens. WF-2 issues one when a review starts and revokes it when it ends. Their
     * validity is measured on the monotonic source the runner measures a run on, never the wall clock (X4-1).
     */
    @Bean
    TokenIssuer mcpTokenIssuer() {
        return TokenIssuers.inMemory();
    }

    /**
     * The feature flag of {@code submit_graph_note} in reviews (REF-4). On unless set {@code false}, as the Decisions
     * (Q4) want it in full reviews, capped at 30 (FIX-38). Asks and explanations serve the tool through their own
     * registries whatever the flag.
     */
    static final String GRAPH_NOTES_FLAG = "graph-notes";

    /** False only when {@code skeptic.features.graph-notes} is {@code false}: absent is on. */
    static boolean graphNotes(SkepticProperties properties) {
        return !Boolean.FALSE.equals(properties.features().get(GRAPH_NOTES_FLAG));
    }

    @Bean
    BearerAuthenticator mcpAuthenticator(TokenIssuer issuer) {
        return new BearerAuthenticator(issuer);
    }

    @Bean
    McpJson mcpJson() {
        return new McpJson();
    }

    @Bean
    ToolCallRunner mcpToolCallRunner(SkepticProperties properties) {
        SkepticProperties.Mcp mcp = properties.mcp();
        return new ToolCallRunner(mcp.callTimeout(), mcp.maxConcurrentCalls(), mcp.maxCallsPerToken());
    }

    /**
     * The ports the tools use. They are optional so the context starts without them. One object may implement
     * several ports (a git reader that is also the diff source, a finding store that is also the query), so a type
     * can match several beans: Spring then picks the primary one, or the one whose name is the parameter's, which are
     * APP-2's bean names. The review's start-up check lists its expected tools from this same bean.
     */
    @Bean
    Ports mcpPorts(
            SkepticProperties properties,
            Optional<PrSnapshots> prSnapshots,
            Optional<FactsStore> factsStore,
            Optional<GitObjects> gitObjects,
            Optional<SubmissionSink> submissionSink,
            Optional<DiffSource> diffSource,
            Optional<ProposalSink> proposalSink,
            Optional<CodeIntel> codeIntel,
            Optional<CodeFacts> codeFacts,
            Optional<CompileErrorSource> compileErrorSource,
            Optional<PlanSource> planSource,
            Optional<OverlayQuery> overlayQuery,
            Optional<PlanTools.UserContexts> userContexts,
            Optional<GraphNoteSink> graphNoteSink) {
        return new Ports(
                prSnapshots.orElse(null),
                factsStore.orElse(null),
                gitObjects.orElse(null),
                submissionSink.orElse(null),
                diffSource.orElse(null),
                proposalSink.orElseGet(RejectingProposalSink::new),
                codeIntel.orElse(null),
                codeFacts.orElse(null),
                compileErrorSource,
                navigation(properties),
                planSource.map(plans ->
                        PlanTools.Sources.of(plans, overlayQuery, userContexts.orElse(PlanTools.UserContexts.NONE))),
                graphNotes(properties) ? graphNoteSink : Optional.empty());
    }

    /** The ports without a plan source, as before WF-5: {@code plan}, {@code unit} and {@code overlay} are not served. */
    Ports mcpPorts(
            SkepticProperties properties,
            Optional<PrSnapshots> prSnapshots,
            Optional<FactsStore> factsStore,
            Optional<GitObjects> gitObjects,
            Optional<SubmissionSink> submissionSink,
            Optional<DiffSource> diffSource,
            Optional<ProposalSink> proposalSink,
            Optional<CodeIntel> codeIntel,
            Optional<CodeFacts> codeFacts,
            Optional<CompileErrorSource> compileErrorSource) {
        return mcpPorts(
                properties,
                prSnapshots,
                factsStore,
                gitObjects,
                submissionSink,
                diffSource,
                proposalSink,
                codeIntel,
                codeFacts,
                compileErrorSource,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }

    /**
     * False when {@code skeptic.features.navigation} is {@code false}: the nine navigation tools are then not served,
     * and the addendum, which names them only when the flag is on, does not name them either (APP4-6). Absent, they
     * are served as before the flag was read, since M3's exit check uses them.
     */
    static boolean navigation(SkepticProperties properties) {
        return !Boolean.FALSE.equals(properties.features().get(NAVIGATION_FLAG));
    }

    /** The feature flag of the navigation tools. */
    static final String NAVIGATION_FLAG = "navigation";

    /** The transport's protocol over the read, submit and navigation tools. */
    @Bean
    McpProtocol mcpProtocol(Ports ports, McpJson json, ToolCallRunner runner) {
        return new McpProtocol(tools(ports, json), McpToolCatalog.fromContract(json.mapper()), runner, json.mapper());
    }

    /**
     * The ports the tools read and write through, null where no bean exists.
     *
     * @param intel with {@code code}, the navigation tools' call graph. Without both the navigation tools are off
     * @param compileErrors the index's compile errors, or {@code compile_errors} answers {@code not_available}
     * @param navigation {@code skeptic.features.navigation}: off, the navigation tools are not served
     * @param plans what the plan, unit and overlay tools read (WF-5): the stored plans, the overlay when
     *     APP-7 gives an {@code OverlayQuery} bean, and each review's own context. Absent, the three are not served
     * @param graphNotes where {@code submit_graph_note} stores (REF-4), present unless the {@code graph-notes} flag is
     *     off. Served with the navigation tools, since it checks every note against the code index
     */
    record Ports(
            @Nullable PrSnapshots snapshots,
            @Nullable FactsStore facts,
            @Nullable GitObjects git,
            @Nullable SubmissionSink submissions,
            @Nullable DiffSource diffs,
            ProposalSink proposals,
            @Nullable CodeIntel intel,
            @Nullable CodeFacts code,
            Optional<CompileErrorSource> compileErrors,
            boolean navigation,
            Optional<PlanTools.Sources> plans,
            Optional<GraphNoteSink> graphNotes) {

        /** The ports without graph notes. */
        Ports(
                @Nullable PrSnapshots snapshots,
                @Nullable FactsStore facts,
                @Nullable GitObjects git,
                @Nullable SubmissionSink submissions,
                @Nullable DiffSource diffs,
                ProposalSink proposals,
                @Nullable CodeIntel intel,
                @Nullable CodeFacts code,
                Optional<CompileErrorSource> compileErrors,
                boolean navigation,
                Optional<PlanTools.Sources> plans) {
            this(
                    snapshots,
                    facts,
                    git,
                    submissions,
                    diffs,
                    proposals,
                    intel,
                    code,
                    compileErrors,
                    navigation,
                    plans,
                    Optional.empty());
        }

        /** The ports without the plan tools. */
        Ports(
                @Nullable PrSnapshots snapshots,
                @Nullable FactsStore facts,
                @Nullable GitObjects git,
                @Nullable SubmissionSink submissions,
                @Nullable DiffSource diffs,
                ProposalSink proposals,
                @Nullable CodeIntel intel,
                @Nullable CodeFacts code,
                Optional<CompileErrorSource> compileErrors,
                boolean navigation) {
            this(
                    snapshots,
                    facts,
                    git,
                    submissions,
                    diffs,
                    proposals,
                    intel,
                    code,
                    compileErrors,
                    navigation,
                    Optional.empty());
        }

        /** The ports with the navigation flag on, as tests build them. */
        Ports(
                @Nullable PrSnapshots snapshots,
                @Nullable FactsStore facts,
                @Nullable GitObjects git,
                @Nullable SubmissionSink submissions,
                @Nullable DiffSource diffs,
                ProposalSink proposals,
                @Nullable CodeIntel intel,
                @Nullable CodeFacts code,
                Optional<CompileErrorSource> compileErrors) {
            this(snapshots, facts, git, submissions, diffs, proposals, intel, code, compileErrors, true);
        }

        /** The read and submit ports only, without the navigation tools. */
        Ports(
                @Nullable PrSnapshots snapshots,
                @Nullable FactsStore facts,
                @Nullable GitObjects git,
                @Nullable SubmissionSink submissions,
                @Nullable DiffSource diffs,
                ProposalSink proposals) {
            this(snapshots, facts, git, submissions, diffs, proposals, null, null, Optional.empty());
        }
    }

    /**
     * The read and submit tools, or empty with a warning when a port they need has no bean. The navigation tools
     * (MCP-3) join them when the code intelligence beans exist, and {@code plan}, {@code unit} and {@code overlay}
     * (WF-5) when a {@link PlanSource} bean does.
     */
    static Optional<ToolRegistry> tools(Ports ports, McpJson json) {
        List<String> missing = new ArrayList<>();
        if (ports.snapshots() == null) {
            missing.add("PrSnapshots");
        }
        if (ports.facts() == null) {
            missing.add("FactsStore");
        }
        if (ports.git() == null) {
            missing.add("GitObjects");
        }
        if (ports.submissions() == null) {
            missing.add("SubmissionSink");
        }
        if (ports.diffs() == null) {
            missing.add("DiffSource");
        }
        PrSnapshots snapshots = ports.snapshots();
        FactsStore facts = ports.facts();
        GitObjects git = ports.git();
        SubmissionSink submissions = ports.submissions();
        DiffSource diffs = ports.diffs();
        if (snapshots == null || facts == null || git == null || submissions == null || diffs == null) {
            log.warn("MCP tools unavailable, /mcp answers 503: no bean for {}", missing);
            return Optional.empty();
        }
        ToolRegistry registry = ReadTools.createRegistry(snapshots, facts, git, json.mapper());
        // The findings store enforces the per-job finding and hint caps itself (FIX-9), so no stored counts here
        // The overlay proposal tools are served only with the real store (APP-7), never with the rejecting stand-in
        boolean overlayTools = !(ports.proposals() instanceof RejectingProposalSink);
        SubmitTools.register(
                registry, submissions, ports.proposals(), git, diffs, json.mapper(), overlayTools, StoredCounts.NONE);
        CodeIntel intel = ports.intel();
        CodeFacts code = ports.code();
        if (!ports.navigation()) {
            log.info("MCP navigation tools off: skeptic.features.{} is false", NAVIGATION_FLAG);
        } else if (intel != null && code != null) {
            if (ports.plans().isPresent()) {
                NavTools.register(
                        registry,
                        intel,
                        code,
                        git,
                        ports.compileErrors(),
                        json.mapper(),
                        ports.plans().get());
            } else {
                NavTools.register(registry, intel, code, git, ports.compileErrors(), json.mapper(), false);
            }
        } else {
            log.warn("MCP navigation tools off: no CodeIntel or CodeFacts bean");
        }
        // submit_graph_note checks every note against the index, so it is served with the navigation tools (REF-4)
        if (ports.navigation()
                && intel != null
                && code != null
                && ports.graphNotes().isPresent()) {
            GraphNoteTools.register(
                    registry, GraphNoteSink.Run.REVIEW, ports.graphNotes().get(), intel, code, json.mapper());
        }
        // The plan tools read no index, so they are served with the navigation tools off too (WF-5)
        if (ports.plans().isPresent() && !registry.listTools().containsAll(PlanTools.TOOLS)) {
            PlanTools.register(registry, ports.plans().get(), json.mapper());
        }
        if (ports.plans().isEmpty()) {
            log.info("MCP plan, unit and overlay tools off: no PlanSource bean");
        }
        return Optional.of(registry);
    }
}
