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
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.nav.CompileErrorSource;
import dev.joao.skeptic.mcp.nav.NavTools;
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
            Optional<CompileErrorSource> compileErrorSource) {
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
                navigation(properties));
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
            boolean navigation) {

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
     * (MCP-3) join them when the code intelligence beans exist, with {@code plan}, {@code unit} and {@code overlay}
     * left out until M4 gives them data.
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
        SubmitTools.register(
                registry, submissions, ports.proposals(), git, diffs, json.mapper(), false, StoredCounts.NONE);
        CodeIntel intel = ports.intel();
        CodeFacts code = ports.code();
        if (!ports.navigation()) {
            log.info("MCP navigation tools off: skeptic.features.{} is false", NAVIGATION_FLAG);
        } else if (intel != null && code != null) {
            NavTools.register(registry, intel, code, git, ports.compileErrors(), json.mapper(), false);
        } else {
            log.warn("MCP navigation tools off: no CodeIntel or CodeFacts bean");
        }
        return Optional.of(registry);
    }
}
