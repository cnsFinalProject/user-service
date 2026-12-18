package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record SignupIdentityRequest(
    @NotBlank String identityVerificationId
) {
}
