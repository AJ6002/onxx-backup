package com.iconnex.edge.configuration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;

public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private final String expectedApiKey;
    private final org.springframework.util.AntPathMatcher pathMatcher = new org.springframework.util.AntPathMatcher();
    
    private static final String[] BYPASS_PATTERNS = {
        "/api/v1/health",
        "/api/v1/health/**",
        "/actuator",
        "/actuator/**",
        "/swagger-ui",
        "/swagger-ui/**",
        "/v3/api-docs",
        "/v3/api-docs/**"
    };

    public ApiKeyAuthFilter(String expectedApiKey) {
        this.expectedApiKey = expectedApiKey;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();

        boolean isBypass = false;
        for (String pattern : BYPASS_PATTERNS) {
            if (pathMatcher.match(pattern, path)) {
                isBypass = true;
                break;
            }
        }

        if (isBypass) {
            filterChain.doFilter(request, response);
            return;
        }

        String apiKey = request.getHeader("X-API-Key");
        boolean isValid = false;
        if (expectedApiKey != null && apiKey != null) {
            isValid = java.security.MessageDigest.isEqual(expectedApiKey.getBytes(), apiKey.getBytes());
        }

        if (isValid) {
            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    "WP500_CLIENT", null, Collections.singletonList(new SimpleGrantedAuthority("ROLE_CLIENT")));
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request, response);
        } else {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\": \"Unauthorized: Invalid or missing X-API-Key header\"}");
        }
    }
}
