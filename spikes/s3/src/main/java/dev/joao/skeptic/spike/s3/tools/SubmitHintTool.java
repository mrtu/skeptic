package dev.joao.skeptic.spike.s3.tools;

import dev.joao.skeptic.spike.s3.auth.JobContext;
import dev.joao.skeptic.spike.s3.auth.JobContextHolder;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * Submit tool that accepts hints with JSON schema validation.
 * Demonstrates validation errors returned as tool errors (not protocol errors).
 */
public class SubmitHintTool {

    private static final Logger log = LoggerFactory.getLogger(SubmitHintTool.class);
    private static final int MAX_TEXT_LENGTH = 1000;

    private static final Map<String, Object> INPUT_SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "kind", Map.of(
                "type", "string",
                "enum", List.of("intent", "risk", "question", "use-case", "test-gap"),
                "description", "Type of hint"
            ),
            "text", Map.of(
                "type", "string",
                "description", "Hint text (max 1000 characters)",
                "maxLength", MAX_TEXT_LENGTH
            )
        ),
        "required", List.of("kind", "text")
    );

    public static McpSyncTool create() {
        Tool tool = Tool.builder("submit_hint", INPUT_SCHEMA)
            .description("Submit a hint (intent, risk, question, use-case, test-gap) for the current job's PR.")
            .build();

        return McpSyncTool.of(tool, (ctx, request) -> McpSyncResponse.result(handle(ctx, request)));
    }

    private static CallToolResult handle(McpRequestContext ctx, CallToolRequest request) {
        JobContext context = JobContextHolder.get();

        Map<String, Object> args = request.arguments();
        String kind = (String) args.get("kind");
        String text = (String) args.get("text");

        log.info("submit_hint({}, <text>) for job {} PR #{}",
            kind, context.jobId(), context.prNumber());

        // Validation - return tool error (not protocol error)
        if (kind == null || kind.isBlank()) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("kind is required and cannot be blank").build())
                .isError(true)
                .build();
        }

        List<String> validKinds = List.of("intent", "risk", "question", "use-case", "test-gap");
        if (!validKinds.contains(kind)) {
            return CallToolResult.builder()
                .addContent(TextContent.builder(
                    String.format("kind must be one of %s, got: %s", validKinds, kind)
                ).build())
                .isError(true)
                .build();
        }

        if (text == null || text.isBlank()) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("text is required and cannot be blank").build())
                .isError(true)
                .build();
        }

        if (text.length() > MAX_TEXT_LENGTH) {
            return CallToolResult.builder()
                .addContent(TextContent.builder(
                    String.format("text must be <= %d characters, got: %d", MAX_TEXT_LENGTH, text.length())
                ).build())
                .isError(true)
                .build();
        }

        // Mock submission - would store to database in production
        String hintId = "hint-" + System.currentTimeMillis();

        log.info("Submitted hint {} for job {} PR #{}", hintId, context.jobId(), context.prNumber());

        return CallToolResult.builder()
            .addContent(TextContent.builder(
                String.format("Hint %s submitted successfully for job %s PR #%d",
                    hintId, context.jobId(), context.prNumber())
            ).build())
            .build();
    }
}
