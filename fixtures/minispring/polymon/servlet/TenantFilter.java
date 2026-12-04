package io.example.polymon.servlet;

import io.example.third_party.servlet.Filter;
import io.example.third_party.servlet.ServletRequest;
import io.example.third_party.servlet.ServletResponse;
import io.example.third_party.servlet.FilterChain;

public class TenantFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) {
        // Extract tenant ID from request
        chain.doFilter(request, response);
    }
}
