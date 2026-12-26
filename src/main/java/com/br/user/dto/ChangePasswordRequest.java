package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * API-USR-21 비밀번호 변경(PUT /api/v1/me/password) 요청 DTO.
 */
public record ChangePasswordRequest(
    @NotBlank(message = "비밀번호 확인 토큰이 필요해요.")
    String verificationToken,
    @NotBlank(message = "새 비밀번호를 입력해 주세요.")
    String newPassword,
    @NotBlank(message = "새 비밀번호 확인을 입력해 주세요.")
    String newPasswordConfirm
) {
    @Override
    public String toString() {
        return "ChangePasswordRequest[verificationToken=****, newPassword=****, newPasswordConfirm=****]";
    }
}
