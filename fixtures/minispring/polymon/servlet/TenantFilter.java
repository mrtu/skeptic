package io.example.polymon.servlet;

import io.example.third_party.servlet.OncePerRequestFilter;
import io.example.third_party.servlet.ServletRequest;
import io.example.third_party.servlet.ServletResponse;
import io.example.third_party.servlet.FilterChain;

/**
 * Servlet filter that runs once per request.
 * Example of extending OncePerRequestFilter.
 */
public class TenantFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(ServletRequest request, ServletResponse response, FilterChain chain) {
        // Extract tenant ID from request headers
        String tenantId = extractTenantId(request);

        try {
            // Set tenant context
            setCurrentTenant(tenantId);
            chain.doFilter(request, response);
        } finally {
            // Clear tenant context
            clearCurrentTenant();
        }
    }

    private String extractTenantId(ServletRequest request) {
        // Stub
        return "default-tenant";
    }

    private void setCurrentTenant(String tenantId) {
        // Stub
    }

    private void clearCurrentTenant() {
        // Stub
    }
}
