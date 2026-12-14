package com.knowledgebase.auth;

import com.knowledgebase.shared.ApiErrors;
import com.knowledgebase.shared.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class AccountSessionFilter extends OncePerRequestFilter {
    private final Accounts accounts;
    private final ApiErrors errors;

    AccountSessionFilter(Accounts accounts, ApiErrors errors) {
        this.accounts = accounts;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = apiPath(request);
        return !path.startsWith("/api/") || (path.equals(SecurityConfig.LOGIN) && "POST".equals(request.getMethod()))
                || (path.equals("/api/v1/auth/csrf") && "GET".equals(request.getMethod()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean rejected;
        try {
            rejected = authentication == null ? requiresAccountBeforeCsrf(request)
                    : !(authentication.getPrincipal() instanceof AccountPrincipal principal)
                            || !accounts.isCurrent(principal);
        } catch (DataAccessException exception) {
            errors.write(request, response, new ApiException(500, "INTERNAL_ERROR", "服务暂时无法处理请求。"));
            return;
        }
        if (rejected) {
            // Leave the stored context alone because a concurrent credential update may be refreshing it.
            errors.write(request, response, Accounts.unauthenticated());
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean requiresAccountBeforeCsrf(HttpServletRequest request) {
        return switch (apiPath(request)) {
            case "/api/v1/auth/profile" -> "PATCH".equals(request.getMethod());
            case "/api/v1/auth/password" -> "PUT".equals(request.getMethod());
            case "/api/v1/auth/avatar" -> "POST".equals(request.getMethod());
            default -> false;
        };
    }

    private static String apiPath(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }
}
