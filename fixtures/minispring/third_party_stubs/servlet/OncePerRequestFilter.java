package io.example.third_party.servlet;

/**
 * Stub for Spring's OncePerRequestFilter.
 * Base class for filters that execute once per request.
 */
public abstract class OncePerRequestFilter implements Filter {

    @Override
    public final void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) {
        doFilterInternal(request, response, chain);
    }

    protected abstract void doFilterInternal(ServletRequest request, ServletResponse response, FilterChain chain);
}
