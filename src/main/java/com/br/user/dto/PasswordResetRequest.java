package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * API-USR-18 비밀번호 재설정 요청 DTO.
 */
public record PasswordResetRequest(
    @NotBlank(message = "본인인증 확인 토큰은 필수입니다.")
    String verificationToken,

    @NotBlank(message = "새 비밀번호는 필수입니다.")
    String newPassword,

    @NotBlank(message = "새 비밀번호 확인은 필수입니다.")
    String newPasswordConfirm
) {
    @Override
    public String toString() {
        return "PasswordResetRequest[verificationToken=***, newPassword=***, newPasswordConfirm=***]";
    }
}
