package dev.joao.skeptic.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Requires a per-session random token on all /api/** requests (DESIGN §13, §14.2). The token is issued at start-up,
 * injected into index.html, and checked on every API request including GETs. /mcp is exempt and gets its own bearer
 * check in MCP-1.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class SessionTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Skeptic-Session";
    private static final String SESSION_TOKEN = generateToken();

    private static String generateToken() {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String getSessionToken() {
        return SESSION_TOKEN;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();

        // /mcp has its own bearer token check
        if (path.startsWith("/mcp")) {
            chain.doFilter(request, response);
            return;
        }

        // Only /api/** needs the session token
        if (!path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        String token = request.getHeader(HEADER);
        if (!SESSION_TOKEN.equals(token)) {
            log.warn("Rejected {} {}: session token missing or invalid", request.getMethod(), path);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        chain.doFilter(request, response);
    }
}
