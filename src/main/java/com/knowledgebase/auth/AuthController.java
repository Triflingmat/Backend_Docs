package com.knowledgebase.auth;

import java.security.Principal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    @GetMapping("/csrf")
    public Token csrf(CsrfToken csrf) {
        return new Token(csrf.getHeaderName(), csrf.getToken());
    }

    @GetMapping("/me")
    public CurrentUser me(Principal principal) {
        return new CurrentUser(principal.getName());
    }

    public record Token(String headerName, String token) {}
    public record CurrentUser(String username) {}
}
