package dev.joao.skeptic.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Only answers pages served from this machine, and only lets them change things on purpose.
 *
 * <p>Binding to 127.0.0.1 keeps other machines out, but not other web pages: any site open in the browser
 * can send requests to loopback. A DNS rebinding site makes its own name resolve to 127.0.0.1 and can then
 * read the responses too, so every request must name a loopback host. A plain cross-site form or
 * {@code fetch} can't read the response but can still post, so anything other than a read must also carry
 * {@code X-Skeptic: 1}. A custom header makes a cross-origin request need a CORS preflight, which Skeptic never
 * grants. {@code Origin} and {@code Sec-Fetch-Site} are checked as well, for the browsers that send them.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoopbackOnlyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Skeptic";

    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]", "::1");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String rejection = rejection(request);
        if (rejection != null) {
            log.warn("Rejected {} {}: {}", request.getMethod(), request.getRequestURI(), rejection);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }

    /** Why the request is refused, null when it may go on. */
    private static String rejection(HttpServletRequest request) {
        String host = request.getHeader("Host");
        // Browsers always send Host. Without one, the server name is the address the request came in on.
        String hostname = hostname(host != null ? host : request.getServerName());
        if (!LOOPBACK_HOSTS.contains(hostname)) {
            return "host " + host + " is not loopback";
        }
        if (SAFE_METHODS.contains(request.getMethod())) {
            return null;
        }
        if (!"1".equals(request.getHeader(HEADER))) {
            return HEADER + " header missing";
        }
        String origin = request.getHeader("Origin");
        if (origin != null && !isLoopbackOrigin(origin)) {
            return "origin " + origin + " is not loopback";
        }
        if ("cross-site".equals(request.getHeader("Sec-Fetch-Site"))) {
            return "cross-site request";
        }
        return null;
    }

    /** The host of a Host header without its port, lower case. IPv6 addresses keep their brackets. */
    static String hostname(String host) {
        if (host == null) {
            return "";
        }
        String name;
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            name = end < 0 ? host : host.substring(0, end + 1);
        } else {
            int colon = host.indexOf(':');
            // more than one colon is a bare IPv6 address, which has no port
            name = colon < 0 || host.indexOf(':', colon + 1) >= 0 ? host : host.substring(0, colon);
        }
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /** {@code null}, which sandboxed frames and file:// pages send, has no scheme and isn't one. */
    private static boolean isLoopbackOrigin(String origin) {
        try {
            URI uri = new URI(origin);
            String scheme = uri.getScheme();
            return ("http".equals(scheme) || "https".equals(scheme))
                    && uri.getHost() != null
                    && LOOPBACK_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
