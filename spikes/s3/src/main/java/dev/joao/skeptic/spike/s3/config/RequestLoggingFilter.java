package dev.joao.skeptic.spike.s3.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Collections;

/**
 * Logs all incoming HTTP requests for debugging.
 * Enable with -Drequest.logging.enabled=true
 */
@Component
@ConditionalOnProperty(name = "request.logging.enabled", havingValue = "true")
@Order(1)
public class RequestLoggingFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        if (request instanceof HttpServletRequest httpRequest) {
            log.info("=== Incoming Request ===");
            log.info("Method: {}", httpRequest.getMethod());
            log.info("URI: {}", httpRequest.getRequestURI());
            log.info("Headers:");

            Collections.list(httpRequest.getHeaderNames()).forEach(headerName -> {
                String value = httpRequest.getHeader(headerName);
                // Redact bearer token
                if ("Authorization".equalsIgnoreCase(headerName) && value != null && value.startsWith("Bearer ")) {
                    value = "Bearer <REDACTED>";
                }
                log.info("  {}: {}", headerName, value);
            });
        }

        chain.doFilter(request, response);
    }
}
