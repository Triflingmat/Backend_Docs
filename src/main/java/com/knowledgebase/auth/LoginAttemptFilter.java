package com.knowledgebase.auth;

import com.knowledgebase.shared.ApiErrors;
import com.knowledgebase.shared.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

final class LoginAttemptFilter extends OncePerRequestFilter {
    private static final long WINDOW = Duration.ofMinutes(1).toNanos();
    private static final int MAX_ATTEMPTS = 10;
    private final ApiErrors errors;
    private long windowStart = System.nanoTime();
    private int attempts;

    LoginAttemptFilter(ApiErrors errors) {
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) ||
                !request.getRequestURI().equals(request.getContextPath() + SecurityConfig.LOGIN);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        MediaType submitted;
        try {
            submitted = MediaType.parseMediaType(request.getContentType());
        } catch (IllegalArgumentException exception) {
            errors.write(request, response, ApiException.unsupported());
            return;
        }
        if (!MediaType.APPLICATION_FORM_URLENCODED.equalsTypeAndSubtype(submitted)) {
            errors.write(request, response, ApiException.unsupported());
            return;
        }
        if (request.getContentLengthLong() > 1024 * 1024L) {
            errors.write(request, response, ApiException.tooLarge());
            return;
        }
        if (!permitAttempt()) {
            response.setHeader("Retry-After", "60");
            errors.write(request, response, new ApiException(429, "TOO_MANY_REQUESTS", "登录请求过于频繁，请稍后再试。"));
            return;
        }
        chain.doFilter(request, response);
    }

    private synchronized boolean permitAttempt() {
        long now = System.nanoTime();
        if (now - windowStart >= WINDOW) {
            windowStart = now;
            attempts = 0;
        }
        if (attempts >= MAX_ATTEMPTS) {
            return false;
        }
        attempts++;
        return true;
    }
}
