package com.knowledgebase.shared;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiRequestFilter extends OncePerRequestFilter {
    public static final String TRACE_ID = ApiRequestFilter.class.getName() + ".traceId";
    private static final Logger log = LoggerFactory.getLogger(ApiRequestFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        request.setAttribute(TRACE_ID, traceId);
        response.setHeader("X-Request-Id", traceId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        long start = System.nanoTime();
        try (MDC.MDCCloseable ignored = MDC.putCloseable("traceId", traceId)) {
            try {
                chain.doFilter(request, response);
            } finally {
                Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                if (route == null) {
                    route = switch (request.getServletPath()) {
                        case "/api/v1/auth/login" -> "/api/v1/auth/login";
                        case "/api/v1/auth/logout" -> "/api/v1/auth/logout";
                        default -> "unmapped";
                    };
                }
                log.atInfo().addKeyValue("http.method", request.getMethod())
                        .addKeyValue("http.route", route)
                        .addKeyValue("http.status_code", response.getStatus())
                        .addKeyValue("duration_ms", (System.nanoTime() - start) / 1_000_000)
                        .log("API request");
            }
        }
    }
}
