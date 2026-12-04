package dev.joao.skeptic.s5

import io.modelcontextprotocol.kotlin.sdk.Tool
import io.modelcontextprotocol.modern.server.McpToolDefinition
import io.modelcontextprotocol.modern.server.ServerCapabilities
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.atomic.AtomicInteger

@SpringBootApplication
class McpServerApplication

fun main(args: Array<String>) {
    runApplication<McpServerApplication>(*args)
}

@Configuration
class McpConfig {

    @Bean
    fun bearerFilter() = Filter { request, response, chain ->
        val req = request as HttpServletRequest
        val res = response as HttpServletResponse

        if (req.requestURI == "/mcp") {
            val auth = req.getHeader("Authorization")
            if (auth == null || !auth.startsWith("Bearer ")) {
                res.sendError(401, "Missing or invalid Authorization header")
                return@Filter
            }
            // In this spike, we accept any bearer token
        }

        chain.doFilter(request, response)
    }
}

@RestController
class McpController {

    private val callCount = AtomicInteger(0)
    private val hints = mutableListOf<Map<String, Any>>()

    private val transport = HttpServletMcpTransport(
        serverInfo = io.modelcontextprotocol.kotlin.sdk.ServerInfo(
            name = "skeptic",
            version = "0.0.1-spike"
        ),
        serverCapabilities = ServerCapabilities(tools = true),
        tools = listOf(
            McpToolDefinition(
                tool = Tool(
                    name = "snapshot",
                    description = "Returns PR snapshot data (mocked for spike)",
                    inputSchema = mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "pr" to mapOf("type" to "number", "description" to "PR number")
                        ),
                        "required" to listOf("pr")
                    )
                ),
                handler = { args ->
                    callCount.incrementAndGet()
                    mapOf(
                        "content" to listOf(
                            mapOf(
                                "type" to "text",
                                "text" to "PR snapshot: number=${args["pr"]}, " +
                                        "title=\"Test PR\", head=\"abc123\""
                            )
                        )
                    )
                }
            ),
            McpToolDefinition(
                tool = Tool(
                    name = "submit_hint",
                    description = "Submit a hint about the code",
                    inputSchema = mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "kind" to mapOf("type" to "string"),
                            "text" to mapOf("type" to "string")
                        ),
                        "required" to listOf("kind", "text")
                    )
                ),
                handler = { args ->
                    hints.add(args)
                    mapOf(
                        "content" to listOf(
                            mapOf(
                                "type" to "text",
                                "text" to "Hint recorded: ${args["kind"]}"
                            )
                        )
                    )
                }
            )
        )
    )

    @PostMapping("/mcp", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun handleMcp(@RequestBody rawRequest: String): String {
        return transport.handleRequest(rawRequest)
    }

    @Bean
    fun mcpTransport() = transport
}
