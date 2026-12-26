package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * API-USR-24 비밀번호 확인(POST /api/v1/me/password/verifications) 요청 DTO.
 */
public record PasswordVerificationRequest(
    @NotBlank(message = "지금 비밀번호를 입력해 주세요.")
    String password,
    @NotNull(message = "확인 용도는 필수입니다.")
    PasswordVerificationPurpose purpose
) {
    @Override
    public String toString() {
        return "PasswordVerificationRequest[password=****, purpose=" + purpose + "]";
    }
}
