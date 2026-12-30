package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

public record KakaoLinkRequest(
    @NotBlank String accessToken
) {
    @Override
    public String toString() {
        return "KakaoLinkRequest[accessToken=***]";
    }
}
