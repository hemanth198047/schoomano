package com.schoomano.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates "Authorization: Bearer smk_..." (an integration API key). A key that is unknown, revoked or expired
 * leaves the request unauthenticated, so it ends in a plain 401.
 */
public class ApiKeyFilter extends OncePerRequestFilter {

    private static final String PREFIX = "Bearer ";

    private final ApiKeyService keys;

    public ApiKeyFilter(ApiKeyService keys) {
        this.keys = keys;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(PREFIX + SessionTokens.API_KEY_PREFIX)) {
            String token = header.substring(PREFIX.length());
            var identity = keys.authenticate(token);
            if (identity.isPresent()) {
                if (!ApiKeyScopes.allows(keys.scopesFor(token), request.getRequestURI())) {
                    response.setStatus(403);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"code\":\"key_scope\",\"detail\":\"This key is not allowed to use this part of the system.\"}");
                    return;
                }
                var wait = keys.refusedFor(token);
                if (wait.isPresent()) {
                    response.setStatus(429);
                    response.setHeader("Retry-After", String.valueOf(wait.get()));
                    response.setContentType("application/json");
                    response.getWriter().write("{\"code\":\"rate_limited\",\"detail\":\"This key has used its requests for this hour. Try again later.\"}");
                    return;
                }
                SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(identity.get(), null, List.of()));
            }
        }
        chain.doFilter(request, response);
    }
}
