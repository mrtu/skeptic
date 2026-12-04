package io.example.third_party.servlet;

public interface FilterChain {
    void doFilter(ServletRequest request, ServletResponse response);
}
