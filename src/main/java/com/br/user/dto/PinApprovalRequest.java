package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * API-USR-09 PIN 인증 및 1회용 승인 토큰 발급 요청 DTO.
 */
public record PinApprovalRequest(
    @NotBlank(message = "PIN은 필수입니다.")
    @Pattern(regexp = "^[0-9]{6}$", message = "PIN은 6자리 숫자여야 합니다.")
    String pin,

    @NotNull(message = "승인 용도는 필수입니다.")
    PinApprovalPurpose purpose,

    Long targetId
) {
    @Override
    public String toString() {
        return "PinApprovalRequest[pin=***, purpose=" + purpose + ", targetId=" + targetId + "]";
    }
}
