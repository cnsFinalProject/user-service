package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record KakaoLoginRequest(
    @NotBlank String authorizationCode,
    @NotBlank @KakaoRedirectUri String redirectUri
) {
    @Override
    public String toString() {
        return "KakaoLoginRequest[authorizationCode=***, redirectUri=***]";
    }
}
