package dev.joao.skeptic.ai.stream;

import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** result event marking the end of a stream with cost, usage and outcome. */
public record ResultEvent(
        long offset,
        int length,
        JsonNode rawJson,
        String subtype,
        String terminalReason,
        int numTurns,
        double totalCostUsd,
        Usage usage,
        Map<String, ModelUsage> modelUsage,
        List<PermissionDenial> permissionDenials)
        implements StreamEvent {

    public record Usage(
            int inputTokens,
            int cacheCreationInputTokens,
            int cacheReadInputTokens,
            int outputTokens,
            OutputTokensDetails outputTokensDetails) {}

    public record OutputTokensDetails(int thinkingTokens) {}

    public record ModelUsage(
            int inputTokens,
            int outputTokens,
            int cacheReadInputTokens,
            int cacheCreationInputTokens,
            int thinkingTokens,
            double costUSD) {}

    /** One entry of {@code permission_denials}: the tool, its call id and the input it was called with. */
    public record PermissionDenial(String toolName, String toolUseId, JsonNode toolInput, JsonNode rawJson) {}
}
