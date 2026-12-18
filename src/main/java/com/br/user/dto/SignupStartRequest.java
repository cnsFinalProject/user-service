package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record SignupStartRequest(
    @NotBlank String loginId,
    @NotBlank String password
) {
}
