package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record KakaoLinkRequest(
    @NotBlank String authorizationCode,
    @NotBlank @KakaoRedirectUri String redirectUri
) {
    @Override
    public String toString() {
        return "KakaoLinkRequest[authorizationCode=***, redirectUri=***]";
    }
}
