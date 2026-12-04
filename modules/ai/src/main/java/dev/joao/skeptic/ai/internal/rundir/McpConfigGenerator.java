package dev.joao.skeptic.ai.internal.rundir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import tools.jackson.databind.ObjectMapper;

/** Generates mcp.json with HTTP transport and bearer token. */
final class McpConfigGenerator {
    private final ObjectMapper objectMapper;

    McpConfigGenerator() {
        this.objectMapper = new ObjectMapper();
    }

    void generate(String mcpUrl, String mcpToken, Path outputPath) throws IOException {
        var root = objectMapper.createObjectNode();
        var servers = root.putObject("mcpServers");
        var skeptic = servers.putObject("skeptic");

        skeptic.put("type", "http");
        skeptic.put("url", mcpUrl);

        var headers = skeptic.putObject("headers");
        headers.put("Authorization", "Bearer " + mcpToken);

        var json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        // The file holds the MCP bearer token, so only the owner may read it. Created with the permission set,
        // never written first and narrowed after
        Files.deleteIfExists(outputPath);
        Files.createFile(
                outputPath, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(outputPath, json, StandardCharsets.UTF_8);
    }
}
