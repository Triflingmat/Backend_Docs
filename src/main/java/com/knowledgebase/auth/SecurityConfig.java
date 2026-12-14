package com.knowledgebase.auth;

import com.knowledgebase.shared.ApiErrors;
import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.JsonRequestLimitFilter;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

@Configuration
public class SecurityConfig {
    static final String LOGIN = "/api/v1/auth/login";

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    SecurityContextRepository securityContexts() {
        return new DelegatingSecurityContextRepository(new RequestAttributeSecurityContextRepository(),
                new HttpSessionSecurityContextRepository());
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, Accounts accounts, ApiErrors errors,
            SecurityContextRepository contexts) throws Exception {
        return http
                .securityContext(context -> context.securityContextRepository(contexts))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(new HttpSessionCsrfTokenRepository())
                        .requireCsrfProtectionMatcher(request -> {
                            String path = request.getRequestURI();
                            return path.startsWith(request.getContextPath() + "/api/") &&
                                    switch (request.getMethod()) {
                                        case "GET", "HEAD", "OPTIONS", "TRACE" -> false;
                                        default -> true;
                                    };
                        }))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf", "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, LOGIN).permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .requestCache(cache -> cache.disable())
                .formLogin(form -> form
                        .loginPage(LOGIN)
                        .loginProcessingUrl(LOGIN)
                        .successHandler((request, response, authentication) -> response.setStatus(204))
                        .failureHandler((request, response, failure) -> errors.write(request, response,
                                failure instanceof AuthenticationServiceException
                                        ? new ApiException(500, "INTERNAL_ERROR", "服务暂时无法处理请求。")
                                        : new ApiException(401, "INVALID_CREDENTIALS", "用户名或密码不正确。"))))
                .logout(logout -> logout
                        .logoutUrl("/api/v1/auth/logout")
                        .deleteCookies("JSESSIONID")
                        .logoutSuccessHandler((request, response, authentication) -> {
                            if (authentication == null) {
                                errors.write(request, response, new ApiException(401, "UNAUTHENTICATED", "请先登录。"));
                            } else {
                                response.setStatus(204);
                            }
                        }))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, failure) -> errors.write(request, response,
                                Accounts.unauthenticated()))
                        .accessDeniedHandler((request, response, failure) -> errors.write(request, response,
                                new ApiException(403, "CSRF_INVALID", "CSRF 令牌无效，请重新获取。"))))
                .addFilterBefore(new LoginAttemptFilter(errors), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new AccountSessionFilter(accounts, errors), CsrfFilter.class)
                .addFilterAfter(new JsonRequestLimitFilter(errors), AuthorizationFilter.class)
                .build();
    }
}
