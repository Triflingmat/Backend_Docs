package com.knowledgebase.auth;

import java.util.List;
import java.util.UUID;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

public final class AccountPrincipal extends User {
    private final UUID id;
    private final long revision;

    AccountPrincipal(UUID id, String username, String passwordHash, long revision) {
        super(username, passwordHash, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        this.id = id;
        this.revision = revision;
    }

    public UUID id() {
        return id;
    }

    long revision() {
        return revision;
    }
}
