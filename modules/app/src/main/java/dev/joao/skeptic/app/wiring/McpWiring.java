package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.BearerAuthenticator;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.McpProtocol;
import dev.joao.skeptic.app.mcp.McpToolCatalog;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.app.mcp.ToolCallRunner;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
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
 * provides a {@link ProposalSink}, the overlay tools stay off and a sink that rejects everything stands in.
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
     * The transport's protocol over the read and submit tools. The ports are optional so the context starts without
     * them. One object may implement several ports (a git reader that is also the diff source, a finding store that
     * is also the query), so a type can match several beans: Spring then picks the primary one, or the one whose
     * name is the parameter's, which are APP-2's bean names.
     */
    @Bean
    McpProtocol mcpProtocol(
            Optional<PrSnapshots> prSnapshots,
            Optional<FactsStore> factsStore,
            Optional<GitObjects> gitObjects,
            Optional<SubmissionSink> submissionSink,
            Optional<DiffSource> diffSource,
            Optional<ProposalSink> proposalSink,
            McpJson json,
            ToolCallRunner runner) {
        Ports ports = new Ports(
                prSnapshots.orElse(null),
                factsStore.orElse(null),
                gitObjects.orElse(null),
                submissionSink.orElse(null),
                diffSource.orElse(null),
                proposalSink.orElseGet(RejectingProposalSink::new));
        return new McpProtocol(tools(ports, json), McpToolCatalog.fromContract(json.mapper()), runner, json.mapper());
    }

    /** The ports the tools read and write through, null where no bean exists. */
    record Ports(
            @Nullable PrSnapshots snapshots,
            @Nullable FactsStore facts,
            @Nullable GitObjects git,
            @Nullable SubmissionSink submissions,
            @Nullable DiffSource diffs,
            ProposalSink proposals) {}

    /** The read and submit tools, or empty with a warning when a port has no bean. */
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
        return Optional.of(registry);
    }
}
