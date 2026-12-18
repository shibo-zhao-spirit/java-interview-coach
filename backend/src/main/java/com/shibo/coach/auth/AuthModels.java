package com.shibo.coach.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class AuthModels {

    private AuthModels() {
    }

    public record Credentials(
            @NotBlank @Email @Size(max = 320) String email,
            @NotNull @Size(min = 8, max = 72) String password) {
    }

    public record UserResponse(String id, String email) {
    }
}
