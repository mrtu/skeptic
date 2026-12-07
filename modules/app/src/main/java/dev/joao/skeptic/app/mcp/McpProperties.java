package dev.joao.skeptic.app.mcp;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Limits of the MCP transport, bound from {@code skeptic.mcp.*}. Kept here until {@code SkepticProperties} has an
 * {@code mcp} section (requested in the APP-5 report).
 *
 * @param maxRequestSize larger request bodies get 413 without being parsed
 * @param callTimeout how long one tool call may run before the agent gets a {@code timeout} tool error
 * @param maxConcurrentCalls tool calls running at once, across all tokens. More get a {@code busy} tool error
 */
@ConfigurationProperties("skeptic.mcp")
public record McpProperties(
        @DefaultValue("1MB") DataSize maxRequestSize,
        @DefaultValue("30s") Duration callTimeout,
        @DefaultValue("8") int maxConcurrentCalls) {

    public McpProperties {
        if (maxRequestSize.toBytes() <= 0 || maxRequestSize.toBytes() > Integer.MAX_VALUE - 1) {
            throw new IllegalArgumentException("skeptic.mcp.max-request-size must be between 1 byte and 2 GB");
        }
        if (callTimeout.isNegative() || callTimeout.isZero()) {
            throw new IllegalArgumentException("skeptic.mcp.call-timeout must be positive");
        }
        if (maxConcurrentCalls < 1) {
            throw new IllegalArgumentException("skeptic.mcp.max-concurrent-calls must be at least 1");
        }
    }
}
