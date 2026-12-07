package dev.joao.skeptic.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Requires a per-session random token on state-changing /api/** requests (DESIGN §13, §14.2). The token is issued at
 * start-up (256 bits from {@link SecureRandom}), injected into index.html, and checked on POST, PUT, PATCH and DELETE.
 * GET, HEAD and OPTIONS pass through. /mcp is exempt and gets its own bearer check in APP-5.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class SessionTokenFilter extends OncePerRequestFilter {
    private static final org.springframework.web.util.UrlPathHelper PATHS = urlPathHelper();

    private static org.springframework.web.util.UrlPathHelper urlPathHelper() {
        org.springframework.web.util.UrlPathHelper helper = new org.springframework.web.util.UrlPathHelper();
        helper.setUrlDecode(true);
        helper.setRemoveSemicolonContent(true);
        return helper;
    }

    public static final String HEADER = "X-Skeptic-Session";

    /** Where the token is issued ({@code POST}), the one state-changing request that needs no token. */
    public static final String SESSION_PATH = "/api/session";

    private static final String SESSION_TOKEN = generateToken();
    private static final byte[] SESSION_TOKEN_BYTES = SESSION_TOKEN.getBytes(StandardCharsets.UTF_8);

    private static String generateToken() {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[32]; // 256 bits
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String getSessionToken() {
        return SESSION_TOKEN;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // The decoded path, as Spring routes it: the raw URI would let /%6Dcp or /%61pi/... skip a prefix test
        String path = PATHS.getPathWithinApplication(request);
        String method = request.getMethod();

        // Read-only methods pass (LoopbackOnlyFilter still applies to them)
        if ("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method)) {
            chain.doFilter(request, response);
            return;
        }

        // /mcp has its own bearer token check (APP-5). Every other state-changing request needs the session token,
        // whatever its path (DESIGN §13, §14.2)
        if (path.equals("/mcp")) {
            chain.doFilter(request, response);
            return;
        }

        // The token's own endpoint: a client asks for the token before it has one. Exactly this method and path
        if ("POST".equals(method) && path.equals(SESSION_PATH)) {
            chain.doFilter(request, response);
            return;
        }

        String token = request.getHeader(HEADER);
        if (token == null || !constantTimeEquals(token)) {
            log.warn("Rejected {} {}: session token missing or invalid", method, path);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        chain.doFilter(request, response);
    }

    /** Constant-time comparison to prevent timing attacks. */
    private static boolean constantTimeEquals(String token) {
        byte[] provided = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(SESSION_TOKEN_BYTES, provided);
    }
}
