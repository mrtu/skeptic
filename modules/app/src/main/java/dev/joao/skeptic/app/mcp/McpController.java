package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.auth.TokenScope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.Collections;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The MCP endpoint at {@code /mcp} (DESIGN §8, §14.2), for the {@code claude} process of a running job.
 *
 * <p>In order, every request must: come from a loopback address (403), carry one valid job token (401, the same
 * answer whatever was wrong with it), be a POST (405), have a JSON body (415) no larger than the limit (413). Only
 * then is the body parsed, and the token's scope is the only scope passed to tools: a review token's {@link
 * ReviewScope} goes to the review's tools, an ask token's {@code AskScope} to that job's own registry from {@link
 * AskRegistries} (THR-5), and an explain token's {@code ExplainScope} to that job's own registry from {@link
 * ExplainRegistries} (AI-9), so no kind reaches another's tools. {@code
 * LoopbackOnlyFilter} has already checked {@code Host}, {@code Origin} and {@code Sec-Fetch-Site}, and
 * {@code SessionTokenFilter} leaves {@code /mcp} to this class.
 *
 * <p>Nothing from the {@code Authorization} header is logged or echoed.
 */
@Slf4j
@RestController
public class McpController {

    public static final String PATH = "/mcp";

    private final BearerAuthenticator authenticator;
    private final McpProtocol protocol;
    private final AskRegistries asks;
    private final ExplainRegistries explains;
    private final McpJson json;
    private final long maxRequestBytes;

    public McpController(
            BearerAuthenticator authenticator,
            McpProtocol protocol,
            AskRegistries asks,
            ExplainRegistries explains,
            McpJson json,
            SkepticProperties properties) {
        this.authenticator = authenticator;
        this.protocol = protocol;
        this.asks = asks;
        this.explains = explains;
        this.json = json;
        this.maxRequestBytes = properties.mcp().maxRequestSize().toBytes();
    }

    @RequestMapping(PATH)
    public void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        if (!fromLoopback(request.getRemoteAddr())) {
            log.warn("Refused {} {} from a non-loopback address", request.getMethod(), PATH);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        BearerAuthenticator.Outcome outcome =
                authenticator.authenticate(Collections.list(request.getHeaders("Authorization")));
        if (outcome.resolved().isEmpty()) {
            log.warn(
                    "Refused {} {}: token {}",
                    request.getMethod(),
                    PATH,
                    outcome.refusal()
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .orElse("refused"));
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        TokenScope scope = outcome.resolved().get();
        Function<byte[], McpProtocol.Response> answer = switch (scope) {
            case TokenScope.Review review ->
                body -> protocol.handle(
                        review.scope(), body, header(request, "Mcp-Method"), header(request, "Mcp-Name"));
            case TokenScope.Ask ask ->
                body -> protocol.handleAsk(
                        ask.scope(),
                        asks.of(ask.scope()),
                        body,
                        header(request, "Mcp-Method"),
                        header(request, "Mcp-Name"));
            case TokenScope.Explain explain ->
                body -> protocol.handleExplain(
                        explain.scope(),
                        explains.of(explain.scope()),
                        body,
                        header(request, "Mcp-Method"),
                        header(request, "Mcp-Name"));
        };
        MDC.put("job", scope.job().value());
        try {
            serve(answer, request, response);
        } catch (RuntimeException e) {
            log.error("MCP request failed", e);
            if (!response.isCommitted()) {
                response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getOutputStream().write(json.internalError());
            }
        } finally {
            MDC.remove("job");
        }
    }

    private void serve(
            Function<byte[], McpProtocol.Response> protocol, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"POST".equals(request.getMethod())) {
            response.setHeader("Allow", "POST");
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!isJson(request.getContentType())) {
            response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
            return;
        }
        Optional<byte[]> body = readBody(request);
        if (body.isEmpty()) {
            log.warn("Refused {} {}: body over {} bytes", request.getMethod(), PATH, maxRequestBytes);
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        McpProtocol.Response answer = protocol.apply(body.get());
        response.setStatus(answer.status());
        if (answer.body().isPresent()) {
            byte[] bytes = json.write(answer.body().get());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
        }
    }

    /** The body, or empty when it is larger than the limit. Reads at most one byte past the limit. */
    private Optional<byte[]> readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > maxRequestBytes) {
            return Optional.empty();
        }
        try (InputStream in = request.getInputStream()) {
            byte[] bytes = in.readNBytes((int) maxRequestBytes + 1);
            return bytes.length > maxRequestBytes ? Optional.empty() : Optional.of(bytes);
        }
    }

    /** The peer address, not a header: {@code X-Forwarded-For} and friends are never trusted here. */
    static boolean fromLoopback(@Nullable String remoteAddress) {
        if (remoteAddress == null) {
            return false;
        }
        try {
            return InetAddress.ofLiteral(remoteAddress).isLoopbackAddress();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isJson(@Nullable String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            return "application".equals(type.getType()) && "json".equals(type.getSubtype());
        } catch (InvalidMediaTypeException e) {
            return false;
        }
    }

    private static Optional<String> header(HttpServletRequest request, String name) {
        return Optional.ofNullable(request.getHeader(name));
    }
}
