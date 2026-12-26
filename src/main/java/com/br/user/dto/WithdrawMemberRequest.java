package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * API-USR-22 회원 탈퇴(POST /api/v1/me/withdrawal) 요청 DTO.
 */
public record WithdrawMemberRequest(
    @NotBlank(message = "비밀번호 확인 토큰이 필요해요.")
    String verificationToken,
    @NotNull(message = "서명한 차용증과 기록 보관 동의 여부는 필수입니다.")
    Boolean retentionConsent
) {
    @Override
    public String toString() {
        return "WithdrawMemberRequest[verificationToken=****, retentionConsent=" + retentionConsent + "]";
    }
}
