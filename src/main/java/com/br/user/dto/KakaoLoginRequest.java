package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record KakaoLoginRequest(
    @NotBlank String accessToken
) {
    @Override
    public String toString() {
        return "KakaoLoginRequest[accessToken=***]";
    }
}
