package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * API-USR-17 아이디 찾기 요청 DTO.
 */
public record FindLoginIdRequest(
    @NotBlank(message = "본인인증 확인 토큰은 필수입니다.")
    String verificationToken
) {
    @Override
    public String toString() {
        return "FindLoginIdRequest[verificationToken=***]";
    }
}
