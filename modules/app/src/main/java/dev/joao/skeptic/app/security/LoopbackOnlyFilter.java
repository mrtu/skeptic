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
 * Only answers requests from this machine (DESIGN §14.2).
 *
 * <p>Every request must come from a loopback peer address, whatever {@code server.address} says. Binding to
 * 127.0.0.1 keeps other machines out, but not other web pages: any site open in the browser can send
 * requests to loopback. A DNS rebinding site makes its own name resolve to 127.0.0.1 and can then read the responses
 * too, so every request must name a loopback host.
 *
 * <p>{@code Origin} and {@code Sec-Fetch-Site} are checked for all /api/** and /mcp requests. Browsers send these
 * headers on cross-origin requests, and {@code Sec-Fetch-Site: same-origin} on same-origin requests. Local processes
 * (curl, {@code bin/skeptic}, claude) send neither header, and are allowed because the {@code Host} check stops DNS
 * rebinding. Only {@code same-origin} and {@code none} (not sent) are accepted; {@code cross-site}, {@code same-site}
 * and other values are rejected.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class LoopbackOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]", "::1");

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
    private static @org.jspecify.annotations.Nullable String rejection(HttpServletRequest request) {
        // The peer first: the bind address can be overridden in the user's config, and then a LAN peer could name
        // a loopback Host. Never a forwarding header
        if (!isLoopbackPeer(request.getRemoteAddr())) {
            return "peer " + request.getRemoteAddr() + " is not loopback";
        }

        String host = request.getHeader("Host");
        // Browsers always send Host. Without one, the server name is the address the request came in on.
        String hostname = hostname(host != null ? host : request.getServerName());
        if (!LOOPBACK_HOSTS.contains(hostname)) {
            return "host " + host + " is not loopback";
        }

        // Origin and Sec-Fetch-Site on every path: a path test on the raw URI can be skipped with percent-encoding
        // (/%61pi/... reaches /api/...), so none is made. Local processes (curl, bin/skeptic, claude) send neither
        // header and pass.
        String origin = request.getHeader("Origin");
        if (origin != null && !isLoopbackOrigin(origin)) {
            return "origin " + origin + " is not loopback";
        }

        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !"same-origin".equals(fetchSite) && !"none".equals(fetchSite)) {
            return "Sec-Fetch-Site " + fetchSite + " not allowed";
        }

        return null;
    }

    /** Whether the TCP peer is this machine: an IP literal in 127.0.0.0/8 or {@code ::1}, never a name. */
    static boolean isLoopbackPeer(@org.jspecify.annotations.Nullable String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return false;
        }
        try {
            return java.net.InetAddress.ofLiteral(remoteAddress).isLoopbackAddress();
        } catch (IllegalArgumentException e) {
            return false;
        }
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
