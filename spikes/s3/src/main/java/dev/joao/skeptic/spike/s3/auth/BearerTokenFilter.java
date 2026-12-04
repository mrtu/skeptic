package dev.joao.skeptic.spike.s3.auth;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;

/**
 * Filter that validates bearer tokens and sets the job context for downstream handlers.
 * Must be registered before the MCP servlet.
 */
@Component
public class BearerTokenFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(BearerTokenFilter.class);
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final TokenStore tokenStore;

    public BearerTokenFilter(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        if (!(request instanceof HttpServletRequest httpRequest) ||
            !(response instanceof HttpServletResponse httpResponse)) {
            chain.doFilter(request, response);
            return;
        }

        // Only filter /mcp requests
        if (!httpRequest.getRequestURI().endsWith("/mcp")) {
            chain.doFilter(request, response);
            return;
        }

        try {
            Optional<String> token = extractBearerToken(httpRequest);

            if (token.isEmpty()) {
                log.warn("Missing Authorization header on {}", httpRequest.getRequestURI());
                httpResponse.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Bearer token required");
                return;
            }

            Optional<JobContext> context = tokenStore.lookup(token.get());

            if (context.isEmpty()) {
                log.warn("Invalid or revoked token: {}", token.get().substring(0, Math.min(8, token.get().length())));
                httpResponse.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or revoked token");
                return;
            }

            // Set context for downstream handlers (works with virtual threads)
            JobContextHolder.set(context.get());
            log.debug("Authenticated request for job {} PR #{}", context.get().jobId(), context.get().prNumber());

            chain.doFilter(request, response);

        } finally {
            JobContextHolder.clear();
        }
    }

    private Optional<String> extractBearerToken(HttpServletRequest request) {
        String authHeader = request.getHeader(AUTHORIZATION_HEADER);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            return Optional.empty();
        }
        return Optional.of(authHeader.substring(BEARER_PREFIX.length()));
    }
}
