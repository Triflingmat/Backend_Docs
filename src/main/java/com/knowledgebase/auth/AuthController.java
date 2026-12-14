package com.knowledgebase.auth;

import com.knowledgebase.auth.Accounts.CurrentUser;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final Accounts accounts;
    private final SecurityContextRepository contexts;

    public AuthController(Accounts accounts, SecurityContextRepository contexts) {
        this.accounts = accounts;
        this.contexts = contexts;
    }

    @GetMapping("/csrf")
    public Token csrf(CsrfToken csrf) {
        return new Token(csrf.getHeaderName(), csrf.getToken());
    }

    @GetMapping("/me")
    public CurrentUser me(@AuthenticationPrincipal AccountPrincipal principal) {
        return accounts.currentUser(principal);
    }

    @PatchMapping(path = "/profile", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CurrentUser updateProfile(@AuthenticationPrincipal AccountPrincipal principal, @RequestBody Profile input,
            HttpServletRequest request, HttpServletResponse response) {
        var updated = accounts.updateProfile(principal, input.displayName(), input.username(), input.currentPassword());
        if (updated.principal() != null) {
            refreshSession(updated.principal(), request, response);
        }
        return updated.profile();
    }

    @PutMapping(path = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updatePassword(@AuthenticationPrincipal AccountPrincipal principal, @RequestBody Password input,
            HttpServletRequest request, HttpServletResponse response) {
        var updated = accounts.updatePassword(principal, input.currentPassword(), input.newPassword());
        refreshSession(updated, request, response);
    }

    @PostMapping(path = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CurrentUser updateAvatar(@AuthenticationPrincipal AccountPrincipal principal,
            MultipartHttpServletRequest request) throws IOException {
        var files = request.getFiles("file");
        if (files.size() != 1 || request.getMultiFileMap().size() != 1) {
            throw Avatar.invalid();
        }
        return accounts.updateAvatar(principal, Avatar.read(files.getFirst()));
    }

    @GetMapping("/avatar")
    public ResponseEntity<byte[]> avatar(@AuthenticationPrincipal AccountPrincipal principal) {
        Avatar avatar = accounts.avatar(principal);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(avatar.mediaType())).body(avatar.bytes());
    }

    private void refreshSession(AccountPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null,
                principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
    }

    public record Token(String headerName, String token) {}
    public record Profile(String displayName, String username,
                          @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String currentPassword) {
        @Override
        public String toString() {
            return "Profile";
        }
    }

    public record Password(@JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String currentPassword,
                           @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String newPassword) {
        @Override
        public String toString() {
            return "Password";
        }
    }
}
