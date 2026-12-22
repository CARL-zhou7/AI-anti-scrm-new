package com.aiscam.antiscam.auth.web.dto;

import com.aiscam.antiscam.auth.domain.User;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.io.Serializable;

public record Account(String id, String username, UserRole role, @JsonIgnore long authVersion) implements Serializable {
    public Account(String id, String username, UserRole role) { this(id, username, role, 0); }

    public static Account from(User user) {
        return new Account(user.getId().toString(), user.getUsername(), user.getRole(), user.getAuthVersion());
    }
}
