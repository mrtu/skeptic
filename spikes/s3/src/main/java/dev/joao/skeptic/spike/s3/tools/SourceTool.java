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
 * Read tool that returns source code lines for a file at a specific range.
 * Plain Java class with JSON schema validation.
 */
public class SourceTool {

    private static final Logger log = LoggerFactory.getLogger(SourceTool.class);

    private static final Map<String, Object> INPUT_SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "path", Map.of(
                "type", "string",
                "description", "File path relative to repository root"
            ),
            "from", Map.of(
                "type", "integer",
                "description", "Starting line number (1-based, optional)"
            ),
            "to", Map.of(
                "type", "integer",
                "description", "Ending line number (1-based, optional)"
            )
        ),
        "required", List.of("path")
    );

    public static McpSyncTool create() {
        Tool tool = Tool.builder("source", INPUT_SCHEMA)
            .description("Read source code lines from a file. Returns content scoped to the current job's PR.")
            .build();

        return McpSyncTool.of(tool, (ctx, request) -> McpSyncResponse.result(handle(ctx, request)));
    }

    private static CallToolResult handle(McpRequestContext ctx, CallToolRequest request) {
        // Access the job context set by the auth filter
        JobContext context = JobContextHolder.get();

        Map<String, Object> args = request.arguments();
        String path = (String) args.get("path");
        Integer from = args.containsKey("from") ? ((Number) args.get("from")).intValue() : null;
        Integer to = args.containsKey("to") ? ((Number) args.get("to")).intValue() : null;

        log.info("source({}, {}, {}) for job {} PR #{}",
            path, from, to, context.jobId(), context.prNumber());

        // Validation - return error if invalid
        if (path == null || path.isBlank()) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("path is required and cannot be blank").build())
                .isError(true)
                .build();
        }

        if (from != null && from < 1) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("from must be >= 1").build())
                .isError(true)
                .build();
        }

        if (to != null && to < 1) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("to must be >= 1").build())
                .isError(true)
                .build();
        }

        if (from != null && to != null && from > to) {
            return CallToolResult.builder()
                .addContent(TextContent.builder("from must be <= to").build())
                .isError(true)
                .build();
        }

        // Mock implementation - would read from git in production
        String content = String.format("// Source from %s lines %d-%d\n// Job: %s, PR: #%d\npublic class Example {}",
            path,
            from != null ? from : 1,
            to != null ? to : 100,
            context.jobId(),
            context.prNumber());

        String responseText = String.format("Source: %s\nJob: %s\nPR: #%d\n\n%s",
            path, context.jobId(), context.prNumber(), content);

        return CallToolResult.builder()
            .addContent(TextContent.builder(responseText).build())
            .build();
    }
}
