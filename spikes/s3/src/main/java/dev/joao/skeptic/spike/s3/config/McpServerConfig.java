package dev.joao.skeptic.spike.s3.config;

import dev.joao.skeptic.spike.s3.auth.BearerTokenFilter;
import dev.joao.skeptic.spike.s3.tools.SourceTool;
import dev.joao.skeptic.spike.s3.tools.SubmitHintTool;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring configuration for the MCP HTTP server using the modern stateless transport.
 * <p>
 * This is the default. Use -Dmcp.transport=streamable for the streamable transport.
 */
@Configuration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    name = "mcp.transport",
    havingValue = "modern",
    matchIfMissing = true
)
public class McpServerConfig {

    private static final Logger log = LoggerFactory.getLogger(McpServerConfig.class);
    private static final String MCP_ENDPOINT = "/mcp";

    @Bean
    public McpServer mcpServer() {
        log.info("Building MCP server");

        // Simple tool repository
        McpSyncToolRepository toolRepository = new McpSyncToolRepository() {
            private final Map<String, McpSyncTool> tools = new LinkedHashMap<>();

            {
                tools.put("source", SourceTool.create());
                tools.put("submit_hint", SubmitHintTool.create());
            }

            @Override
            public ToolsPage list(McpRequestContext ctx, String cursor) {
                return ToolsPage.of(tools.values().stream().map(McpSyncTool::definition).toList());
            }

            @Override
            public McpSyncTool find(McpRequestContext ctx, String name) {
                return tools.get(name);
            }
        };

        return McpServer.builder()
            .serverInfo(Implementation.builder("skeptic-s3-spike", "0.0.1").build())
            .feature(ToolsFeature.ofSync(toolRepository))
            .build();
    }

    @Bean
    public ServletContextInitializer mcpServletInitializer(McpServer mcpServer) {
        return servletContext -> {
            log.info("Registering MCP HTTP transport at {}", MCP_ENDPOINT);

            // Build the HTTP transport
            HttpServletMcpTransport transport = HttpServletMcpTransport.builder(mcpServer)
                .endpoint(MCP_ENDPOINT)
                .httpHeaderValidator(DefaultServerTransportSecurityValidator.builder()
                    .allowedOrigin("http://localhost:*")
                    .allowedOrigin("http://127.0.0.1:*")
                    .build())
                .build();

            // Register the MCP servlet
            ServletRegistration.Dynamic mcpServlet = servletContext.addServlet("mcpServlet", transport);
            mcpServlet.addMapping(MCP_ENDPOINT);
            mcpServlet.setAsyncSupported(true);
            mcpServlet.setLoadOnStartup(1);

            log.info("MCP server configured with tools: source, submit_hint");
        };
    }
}
