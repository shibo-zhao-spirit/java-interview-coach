package com.shibo.coach.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthModels {

    private AuthModels() {
    }

    public record Credentials(
            @NotBlank @Email @Size(max = 320) String email,
            @NotNull @Size(min = 8, max = 72) String password) {
    }

    public record EmailRequest(@NotBlank @Email @Size(max = 320) String email) {}

    public record VerifiedCredentials(
            @NotBlank @Email @Size(max = 320) String email,
            @NotNull @Size(min = 8, max = 72) String password,
            @NotNull @Pattern(regexp = "[0-9]{6}", message = "请输入 6 位数字验证码") String code) {}

    public record UserResponse(String id, String email) {
    }
}
