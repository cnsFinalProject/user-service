package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * API-USR-23 PIN 변경(PATCH /api/v1/me/pin) 요청 DTO.
 */
public record ChangePinRequest(
    @NotBlank(message = "PIN 승인 토큰이 필요해요.")
    String approvalToken,
    @NotBlank(message = "새 PIN을 입력해 주세요.")
    String pin,
    @NotBlank(message = "새 PIN 확인을 입력해 주세요.")
    String pinConfirm
) {
    @Override
    public String toString() {
        return "ChangePinRequest[approvalToken=****, pin=****, pinConfirm=****]";
    }
}
