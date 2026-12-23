package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record TokenRefreshRequest(
    @NotBlank(message = "리프레시 토큰을 입력해 주세요.")
    String refreshToken
) {
}
