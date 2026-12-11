package io.example.polymon.servlet;

import io.example.third_party.servlet.Filter;
import io.example.third_party.servlet.FilterChain;
import io.example.third_party.servlet.ServletRequest;
import io.example.third_party.servlet.ServletResponse;

/** A filter implementing Filter directly. */
public class AuditFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) {
        chain.doFilter(request, response);
    }
}
