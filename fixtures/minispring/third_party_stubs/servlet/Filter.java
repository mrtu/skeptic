package io.example.third_party.servlet;

public interface Filter {
    void doFilter(ServletRequest request, ServletResponse response, FilterChain chain);
}
